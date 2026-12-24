package app.talaria.jobs

import kotlinx.coroutines.delay
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.talaria.api.ApiException
import app.talaria.api.HermesClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant

/** Why there's no list. A failed load is never an empty one. */
enum class JobsProblem { NoScheduler, Offline, KeyRejected, KeyUnreadable, Restarting, Other }

/** [path]: null for what has a request of its own ([JobsModel.save], [JobsModel.delete]). */
enum class JobAction(val path: String?) { Pause("pause"), Resume("resume"), RunNow("run"), Save(null), Delete(null) }

/**
 * Run now requests that may have left the phone, kept so that not even a restart of the app
 * forgets one. One per address and job, whoever makes it: a model left over from before a key change shares them.
 */
interface RunIntents {
    /** Job to how long (ms) it's still held. Throws if they can't be read: that is never "none". */
    suspend fun load(): Map<String, Long>
    /** In one step: refuses (null) while an earlier one may still be open, or notes this one and returns its own mark. */
    suspend fun reserve(jobId: String): String?
    /** Crosses out that one, never a later one. */
    suspend fun clear(jobId: String, mark: String)
}

/**
 * Scheduled jobs of one agent at one address: read, pause, resume, run now, make, change, delete (§7.12). There is one per agent for the whole
 * app, so leaving and reopening the screen can't forget an action on its way. An action reads the list first, is posted
 * exactly once, and the list is read again afterwards: what Hermes then says is what the screen shows.
 */
class JobsModel(
    val client: HermesClient, private val agentName: () -> String,
    /** Outlives the screens: actions finish even if the screen is left. Main thread. */
    private val scope: CoroutineScope,
    private val intents: RunIntents,
    /** False once the agent's address or key has changed: an action not yet sent is then dropped. */
    private val current: () -> Boolean = { true },
    private val now: () -> Instant = Instant::now,
    /** Time since the phone started: unlike [now] nobody can set it. Every hold and limit goes by this one. */
    private val elapsed: () -> Long = android.os.SystemClock::elapsedRealtime,
) {
    /** Where results are told: whatever screen is open now. [explain] is for what must be read in full. */
    var say: (String) -> Unit = {}
    var explain: (String) -> Unit = {}

    /** Null until a list has been read. */
    var jobs by mutableStateOf<List<Job>?>(null)
        private set
    var problem by mutableStateOf<JobsProblem?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var readAt by mutableStateOf<Instant?>(null)
        private set
    /** A Resume that would start an overdue run: the job and the time it was due. The screen asks, then acts with that time. */
    var confirmResume by mutableStateOf<Pair<String, Instant>?>(null)
        private set
    /** Jobs with an action on its way: their buttons are off. */
    private val busy = mutableStateMapOf<String, JobAction>()
    /** Jobs whose last action couldn't be confirmed: their buttons stay off until the list has been read again. */
    private val unsure = mutableStateMapOf<String, Long>()
    /** A Run now that may or may not have arrived: not offered again until then. Null until the saved ones are read. */
    private val held = mutableStateMapOf<String, Long>()
    private var heldLoaded by mutableStateOf(false)
    /** The job as it was when Run now was asked for: tells whether that run has come since. */
    private val asked = HashMap<String, Job>()
    /** The saved ones couldn't be read: Run now stays off until they can. */
    var notesUnreadable by mutableStateOf(false)
        private set
    /** Orders actions and reads: a read only settles actions that were over before it began. */
    private var tick = 0L
    /** One read at a time, so an older answer can't replace a newer one. */
    private val reading = Mutex()

    init { scope.launch { loadHeld() } }

    private suspend fun loadHeld() {
        if (heldLoaded) return
        val all = try { intents.load() } catch (e: CancellationException) { throw e } catch (_: Exception) { notesUnreadable = true; return }
        val t = elapsed()
        all.forEach { (id, left) -> hold(id, maxOf(t + left, held[id] ?: 0)) }
        notesUnreadable = false; heldLoaded = true
    }

    fun busy(id: String): JobAction? = busy[id]
    /** Something the owner asked for is on its way. */
    val acting: Boolean get() = busy.isNotEmpty()
    fun unsure(id: String): Boolean = id in unsure
    fun holding(id: String): Boolean = held[id]?.let { elapsed() < it } == true

    /**
     * Holds Run now back until [until] (on the running clock) and ends the hold itself then: a change the screen sees, so
     * "asked just now" goes and Run now comes back without anything else having to redraw the card.
     */
    private fun hold(id: String, until: Long) {
        held[id] = until
        scope.launch {
            while (elapsed() < until) delay((until - elapsed()).coerceIn(50, 1_000))
            if (held[id] == until) held.remove(id)
        }
    }
    fun canAct(j: Job): Boolean = j.actionable && busy[j.id] == null && j.id !in unsure
    fun canRun(j: Job): Boolean = heldLoaded && canAct(j) && j.runnable(now()) && !holding(j.id)
    fun dismissResume() { confirmResume = null }

    fun load() { if (!loading) scope.launch { loadHeld(); read() } }

    /** Returns true if the list is now what the agent says. */
    private suspend fun read(): Boolean = reading.withLock {
        loading = true
        try {
            val asOf = tick
            val list = client.jobs().map(Job::parse)
            if (!current()) return false // another machine or key by now: this answer isn't that one's
            jobs = list
            problem = null
            readAt = now()
            unsure.filterValues { it <= asOf }.keys.toList().forEach { unsure.remove(it) }
            true
        } catch (e: ApiException) {
            problem = when {
                e.status == 501 || e.kind == ApiException.Kind.NotFound -> JobsProblem.NoScheduler
                e.keyUnreadable -> JobsProblem.KeyUnreadable
                e.kind == ApiException.Kind.Network -> JobsProblem.Offline
                e.kind == ApiException.Kind.Unauthorized -> JobsProblem.KeyRejected
                e.kind == ApiException.Kind.Unavailable -> JobsProblem.Restarting
                else -> JobsProblem.Other
            }
            false
        } finally {
            loading = false
        }
    }

    /** [confirmedDue]: the owner has agreed to a Resume that may start the run that was due then. */
    fun act(j: Job, action: JobAction, confirmedDue: Instant? = null, note: String? = null) {
        val path = action.path ?: return
        if (!canAct(j) || (action == JobAction.RunNow && !canRun(j))) return
        val id = j.id
        confirmResume = null
        busy[id] = action
        scope.launch {
            var mark: String? = null
            val began = elapsed()
            if (action == JobAction.RunNow) {
                // Reserved before the list is read: whoever comes second, also from before a key change or with another
                // entry for the same address, reads nothing and sends nothing.
                mark = try { intents.reserve(id) } catch (e: CancellationException) { throw e } catch (_: Exception) {
                    busy.remove(id); say("Your phone couldn't save that. Nothing was sent."); return@launch // without that record it isn't sent
                }
                if (mark == null) { asked.remove(id); hold(id, began + HOLD_MS); busy.remove(id); say("It may have been asked for just now. Nothing was sent."); return@launch }
                hold(id, began + HOLD_MS)
            }
            // What the agent says now decides, not a list that may be old (another phone, a schedule, a pause).
            val ok = read()
            val before = jobs?.firstOrNull { it.id == id }
            val why = when {
                !current() -> "${agentName()} was changed. Nothing was sent."
                !ok && problem == JobsProblem.KeyUnreadable -> "Couldn't read the key on this phone. Nothing was sent."
                !ok -> "Couldn't reach ${agentName()}. Nothing was sent."
                else -> notNow(before, action)
            } ?: "That took too long. Nothing was sent.".takeIf { mark != null && elapsed() - began > FRESH_MS } // a slow phone or network: what was read may no longer hold
            if (why != null) { mark?.let { held.remove(id); forget(id, it) }; busy.remove(id); say(why); return@launch }
            before!!
            if (mark != null) asked[id] = before
            if (action == JobAction.Resume && before.missedRun(now()) && before.nextRun != confirmedDue) {
                busy.remove(id); confirmResume = id to before.nextRun!!
                return@launch
            }
            unsure[id] = ++tick
            val refused: ApiException? = try { client.jobAction(id, path, note?.takeIf { action == JobAction.RunNow && it.isNotBlank() }?.trim()); null } catch (e: ApiException) { e }
            val unknown = refused != null && !definite(refused, action)
            // One cooldown after every request, whatever the list then shows (it may be another phone's run). Only Hermes
            // itself saying that it did nothing ends it early.
            if (mark != null && refused != null && !unknown) { held.remove(id); forget(id, mark) }
            unsure[id] = ++tick // until a read that starts after this says otherwise
            val fresh = read()
            busy.remove(id)
            val after = jobs?.firstOrNull { it.id == id }.takeIf { fresh }
            val (text, long) = outcome(before, action, refused, unknown, fresh, after)
            if (long) explain(text) else say(text)
        }
    }

    /** A record that can't be crossed out only means Run now comes back a little later. */
    private suspend fun forget(id: String, mark: String) { try { intents.clear(id, mark) } catch (e: CancellationException) { throw e } catch (_: Exception) { } }

    /** Did Hermes itself answer that it did nothing? Anything else may or may not have happened. */
    private fun definite(e: ApiException, action: JobAction): Boolean = when {
        e.code == "gateway_draining" -> true
        e.status in listOf(0, 408, 429, 502, 503, 504) || e.kind == ApiException.Kind.Network -> false
        !e.fromAgent -> false // something in between can send any number
        e.status >= 500 -> action != JobAction.RunNow // a store error: for Run now, not worth the risk of a second one
        else -> true
    }

    private fun notNow(j: Job?, action: JobAction): String? = when {
        j == null -> "That job is no longer on ${agentName()}."
        j.finished -> "It has finished. Nothing was sent."
        action == JobAction.Pause -> if (j.paused) "It's already paused." else null
        action == JobAction.Resume -> if (j.paused) null else "It's already on."
        j.paused -> "It's paused now. Nothing was sent."
        j.running -> "It's already running."
        j.queued -> "It's already waiting to start."
        j.dueSoon(now()) -> "It's about to run by itself. Nothing was sent."
        else -> null
    }

    /** What to say, and whether it must be read in full. */
    private fun outcome(j: Job, action: JobAction, refused: ApiException?, unknown: Boolean, fresh: Boolean, after: Job?): Pair<String, Boolean> {
        val agent = agentName()
        if (refused != null && !unknown) return when {
            refused.kind == ApiException.Kind.Unauthorized -> "$agent rejected the key. Nothing changed." to false
            refused.code == "gateway_draining" -> "$agent is restarting. Nothing changed." to false
            refused.kind == ApiException.Kind.NotFound && fresh && after == null -> "That job is no longer on $agent." to false
            else -> ("$agent refused: " + (app.talaria.run.Failure.plain(refused.said) ?: "no reason given")) to true
        }
        if (action == JobAction.RunNow) return when {
            after?.running == true -> "It's running." to false
            after?.queued == true -> "Asked. It starts within a minute." to false
            after?.ranSince(j) == true -> "It has run since. See the result below." to false
            !unknown -> "Asked. Refresh to see it start." to false
            else -> ("There was no clear answer, so “${j.name}” may or may not have been asked to run. Nothing is sent again by itself. " +
                "Look at this list again in a few minutes before you try once more.") to true
        }
        if (!fresh) return "Couldn't reach $agent to check that. Refresh before trying again." to true
        if (after == null) return "That job is no longer on $agent." to false
        return when (action) {
            JobAction.Pause -> if (after.paused) "Paused “${after.name}”" to false else "“${j.name}” is not paused. Check it before trying again." to true
            else -> if (after.enabled && !after.paused) "Resumed “${after.name}”" to false else "“${j.name}” is still paused. Check it before trying again." to true
        }
    }

    // ---- #159: make, change, delete. As the actions above: the list first, one request, never repeated, then the list again. ----

    /** A new job may have been made just now, without a clear answer: another isn't sent until that can have settled. */
    val creating: Boolean get() = holding(NEW)

    /** A run was asked for a moment ago, and the list doesn't show yet that it came: the request may still be on its way. */
    private fun runMayCome(j: Job) = holding(j.id) && asked[j.id].let { it == null || !j.running && !j.ranSince(it) }

    /** Why [j]'s time can't be changed right now, or null. [once]: into a single run. */
    private fun timeWaits(j: Job, once: Boolean): String? = when {
        !heldLoaded -> "Your phone couldn't read whether a run was asked for just now."
        // A new time writes over a run that waits. One that is going on is, once over, counted as a one-off's only run: it would never run at its time.
        j.queued || j.running && (j.once || once) -> "A run of it is on its way. Change when it runs once that has ended."
        runMayCome(j) -> "A run of it may have been asked for just now. Change when it runs in a few minutes."
        once && !j.once && !j.paused && j.dueSoon(now()) -> "It's about to run by itself. Save this once it has run, or pause it first."
        else -> null
    }

    /** Why the list that was just asked for can't be gone by, or null. */
    private fun unread(ok: Boolean): String? = agentName().let { agent ->
        when {
            !current() -> "$agent was changed."
            ok -> null
            problem == JobsProblem.KeyUnreadable -> "Couldn't read the key on this phone."
            problem == JobsProblem.KeyRejected -> "$agent rejected the key."
            problem == JobsProblem.NoScheduler -> "$agent has no scheduler."
            else -> "Couldn't reach $agent."
        }
    }

    /** Hermes itself said that it did nothing. Its 5xx (but 501) may come after the change was written. */
    private fun turnedDown(e: ApiException) = e.fromAgent && (e.status == 501 || e.status in 400..499 && e.status !in listOf(408, 424, 425, 429))

    /** Hermes' own refusals in plain words. */
    private fun refusal(e: ApiException): String {
        val agent = agentName(); val said = e.said.orEmpty()
        return when {
            e.kind == ApiException.Kind.Unauthorized -> "$agent rejected the key."
            e.status == 501 -> "$agent has no scheduler."
            "in the past" in said -> "That time has already passed. Choose a later one."
            BAD_WHEN.containsMatchIn(said) -> "$agent doesn't understand when it should run. Under Custom, write it as Hermes does: “every 2h”, “weekdays at 9am” or “0 9 * * *”."
            said.startsWith("Blocked") -> "$agent's safety check stopped it because of what it should do. Write that differently."
            else -> "$agent didn't accept it: " + (app.talaria.run.Failure.plain(said) ?: "no reason given")
        }
    }

    /** Saves [f]; when it's done [forms] lets go of it, and until then what was typed stays. [twinOk]: the owner wants a second one of the same. */
    fun save(f: JobForm, forms: JobForms, twinOk: Boolean = false) {
        val key = f.base?.id ?: NEW
        if (f.saving || f.newer != null) return
        if (busy[key] != null) { f.problem = "Something else is on its way for this job. Try again in a moment."; return }
        val text = f.text
        f.saving = true; f.problem = null; f.twins = emptyList()
        busy[key] = JobAction.Save
        scope.launch {
            try { if (f.base == null) create(f, forms, text, twinOk) else change(f, forms, f.base, text) } finally { busy.remove(key); f.saving = false }
            if (forms.open === f && !f.shown) say("“${text.name.trim()}” may not have been saved. Open Scheduled to see why.")
        }
    }

    private suspend fun create(f: JobForm, forms: JobForms, text: JobText, twinOk: Boolean) {
        val agent = agentName(); val body = text.create(); val name = text.name.trim()
        fun no(why: String) { f.problem = "$why Nothing was sent." }
        loadHeld()
        if (!heldLoaded) return no("Your phone couldn't read whether a job was made just now.")
        // Noted on the phone before anything is sent, as Run now is: not even a restart of the app makes it twice.
        val began = elapsed()
        val mark = try { if (creating) null else intents.reserve(NEW) } catch (e: CancellationException) { throw e } catch (_: Exception) { return no("Your phone couldn't save that.") }
        if (mark == null) { if (!creating) hold(NEW, began + HOLD_MS); return no("A job may have been made just now. Look at the list in a few minutes.") }
        hold(NEW, began + HOLD_MS)
        suspend fun free() { held.remove(NEW); forget(NEW, mark) }
        val ok = read()
        val before = jobs.orEmpty()
        (unread(ok) ?: "That took too long.".takeIf { elapsed() - began > FRESH_MS })?.let { free(); return no(it) }
        // Also as it was when it may have been made: a word put right since doesn't make it another job.
        val twins = if (twinOk) emptyList() else before.filter { !it.finished && (text.twinOf(it.def) || f.lostText?.twinOf(it.def) == true) }
        if (twins.isNotEmpty()) { free(); f.twins = twins; return }
        val e: ApiException? = try { client.createJob(body); null } catch (e: ApiException) { e }
        val fresh = read()
        val known = before.map { it.id }.toSet()
        val savedOnly = e != null && e.status == 424 && e.fromAgent // `CronSchedulerRegistrationError`: kept, but not yet set going
        when {
            e == null || savedOnly || !turnedDown(e) && fresh && jobs.orEmpty().any { it.id !in known && text.twinOf(it.def) } -> {
                free(); forms.done(f)
                if (savedOnly) explain("“$name” was saved on $agent, but isn't set going yet. Don't make it again: pause it and resume it to try once more.") else say("“$name” was made")
            }
            turnedDown(e) -> { free(); f.problem = refusal(e) }
            // The note stays: for a few minutes no other is sent, and after that a job that did arrive is seen first.
            else -> {
                f.lostAt = now(); f.lostOn = agent; f.lostText = text; forms.lost(f)
                explain("There was no clear answer from $agent, so “$name” may or may not have been made. Nothing is sent again by itself. " +
                    "Look at this list again in a few minutes before you make it once more. What you typed is kept under New job on $agent.")
            }
        }
    }

    private suspend fun change(f: JobForm, forms: JobForms, base: Job, text: JobText) {
        val agent = agentName(); val id = base.id
        fun no(why: String) { f.problem = "$why " + if (f.sentText == null) "Nothing was saved." else "This time nothing was saved." }
        fun saved(j: Job?) { forms.done(f); say(if (j?.paused == true) "Saved. It's still paused." else "Saved") }
        fun changed(j: Job) { f.newer = j; f.problem = "“${base.name}” was changed on $agent since you opened it, so your changes weren't saved over it." }
        // An earlier request of this form got no clear answer, and the job isn't what it was: never "not saved".
        fun unclear(j: Job) {
            if (text == f.sentText && j.def.has(text.changes(j, f.first)) == null) {
                forms.done(f); explain("There was no clear answer from $agent, so your change to “${j.name}” may or may not have been saved. The list now says: ${j.scheduleShown()}. Look at it there before you change it again.")
            } else {
                f.newer = j; f.problem = "There was no clear answer from $agent, and “${base.name}” isn't as it was when you opened it. Your change may have been saved, or somebody else changed it. Open it as it is now to check."
            }
        }
        loadHeld()
        val began = elapsed()
        val ok = read()
        val j = jobs?.firstOrNull { it.id == id }
        (unread(ok) ?: "That took too long.".takeIf { elapsed() - began > FRESH_MS })?.let { return no(it) }
        if (j == null) return no("That job is no longer on $agent.")
        if (j.finished) return no("It has finished, so it can't be changed.")
        val body = text.changes(j, f.first) // from the job as it is now: it may have run since the form opened
        if (j.def != base.def) return if (j.def.has(body) == true) saved(j) else if (f.sentText != null) unclear(j) else changed(j) // an earlier try that did arrive, or somebody else
        if (body.isEmpty()) return saved(j)
        if ("schedule" in body) timeWaits(j, text.oneOff)?.let { return no(it) }
        unsure[id] = ++tick
        val e: ApiException? = try { client.updateJob(id, body); null } catch (e: ApiException) { e }
        unsure[id] = ++tick
        val fresh = read()
        val after = jobs?.firstOrNull { it.id == id }.takeIf { fresh }
        if (e != null && !turnedDown(e)) f.sentText = text
        when {
            e == null -> saved(after)
            fresh && after == null -> no("That job is no longer on $agent.")
            turnedDown(e) -> no(refusal(e))
            after == null -> f.problem = "Couldn't reach $agent to check whether that was saved. Try again: the app looks first."
            after.def.has(body) == true -> saved(after)
            after.def == base.def -> f.problem = "There was no clear answer from $agent, and “${base.name}” is as it was. Save again if you still want to change it."
            else -> unclear(after)
        }
    }

    /** The owner said yes to deleting [j], as it was shown. */
    fun delete(j: Job) {
        if (!canAct(j)) return
        val id = j.id
        busy[id] = JobAction.Delete
        scope.launch {
            val agent = agentName(); val began = elapsed()
            val ok = read()
            val now = jobs?.firstOrNull { it.id == id }
            val why = (unread(ok) ?: "That took too long.".takeIf { elapsed() - began > FRESH_MS })?.let { "$it Nothing was deleted." } ?: if (now == null) "That job is no longer on $agent." else null
            if (why != null) { busy.remove(id); say(why); return@launch }
            if (now!!.def != j.def) { busy.remove(id); explain("“${j.name}” was changed on $agent just now, so it wasn't deleted. Look at it first."); return@launch }
            unsure[id] = ++tick
            val e: ApiException? = try { client.deleteJob(id); null } catch (e: ApiException) { e }
            unsure[id] = ++tick
            val fresh = read()
            busy.remove(id)
            val gone = fresh && jobs.orEmpty().none { it.id == id }
            when {
                e == null || gone -> say("Deleted")
                turnedDown(e) -> explain("${refusal(e)} Nothing was deleted.")
                !fresh -> explain("Couldn't reach $agent to check whether “${j.name}” was deleted. Refresh before trying again.")
                else -> explain("There was no clear answer from $agent, and “${j.name}” is still there. Check it before trying again.")
            }
        }
    }

    companion object {
        /** The place of "a new job" where a job's id goes otherwise: no id looks like it. */
        const val NEW = "new"
        private val BAD_WHEN = Regex("(?i)^(invalid (schedule|duration|cron|timestamp)|schedule )")

        /** From reserving on: 10 s to read, up to a minute for the answer, and almost two minutes more for a request that is late. */
        const val HOLD_MS = 180_000L
        /** A list older than this no longer speaks for the job. */
        const val FRESH_MS = 10_000L
    }
}

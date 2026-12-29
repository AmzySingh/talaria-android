package app.talaria

import android.content.Context
import android.net.ConnectivityManager
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.talaria.api.HermesClient
import app.talaria.api.approvalDeadline
import app.talaria.data.AgentConfig
import app.talaria.data.AppStore
import app.talaria.data.ChatCache
import app.talaria.data.KeystoreCipher
import app.talaria.data.SecretCipher
import app.talaria.run.RunRegistry
import app.talaria.ui.agents.AgentHealth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Hand-rolled dependency graph: one per process. */
class AppGraph(
    val context: Context,
    cipher: SecretCipher = KeystoreCipher(),
    parentScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    val http: OkHttpClient = HermesClient.defaultHttp(),
    cacheDir: File = File(context.cacheDir, "chats"),
    observeProcess: Boolean = true,
    dataStore: androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>? = null,
    timing: app.talaria.run.Timing = app.talaria.run.Timing(),
    bootNow: (() -> app.talaria.run.Boot)? = null,
    attachDir: File = File(context.noBackupFilesDir, "attached"),
    /** Whether the app starts as on screen. On a phone Android says so a moment later. */
    startsInFront: Boolean = !observeProcess,
) {
    /**
     * The app's own work, which outlives screens. Storage that is full or can't be read (or a network failure no caller
     * caught) only fails that one piece of work; each caller that can say so, says so. It never takes the app down.
     * Anything else is a bug and still crashes, as it would have.
     */
    val scope: CoroutineScope = CoroutineScope(parentScope.coroutineContext + kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
        if (e !is java.io.IOException) Thread.currentThread().let { t -> (t.uncaughtExceptionHandler ?: Thread.getDefaultUncaughtExceptionHandler())?.uncaughtException(t, e) }
    })
    val store = if (dataStore != null) AppStore(dataStore, cipher) else AppStore(context, cipher)
    val pins = app.talaria.data.PinStore(File(attachDir.parentFile, "pinboards"), cipher, store, scope)
    /** 1.11.1 (#118): the Pocket inbox (Notes in Saved): notes, photos and shared links kept for later, encrypted, for a week. */
    val collected = app.talaria.data.Collected(File(attachDir.parentFile, "collected"), cipher, scope)
    val cache = ChatCache(cacheDir)
    /** By project: what is typed over it and not saved yet. */
    internal val projectBoxes = ConcurrentHashMap<String, app.talaria.ui.project.ProjectBox>()
    /** What is typed over a project goes with it, also when that went because its agent or one of its chats did. */
    internal suspend fun dropProjectBoxes() {
        val had = projectBoxes.keys.toSet(); if (had.isEmpty()) return
        val there = try { store.projectShelf.first() } catch (_: java.io.IOException) { return }
        projectBoxes.keys.removeAll(had - there.projects.mapTo(HashSet()) { it.id } - there.unreadable.toSet())
    }
    /** Where the cache is read and written: off the main thread, one at a time, so a later write is never overtaken by an earlier one. */
    val cacheIo = Dispatchers.IO.limitedParallelism(1)
    val allowCleartextLocalhost: Boolean = BuildConfig.ALLOW_LOCAL_HTTP
    /** #57: how long undo send waits. */
    val undoMs = timing.undoMs

    val agents: StateFlow<List<AgentConfig>> = store.agents.stateIn(scope, SharingStarted.Eagerly,
        runBlocking { store.agentsNow() })

    /** Read before the first screen: it must never show in other colours first. A phone that can't read it shows the usual ones. */
    val look: StateFlow<app.talaria.ui.theme.Look> = store.settings.map { it.look }
        .let { f -> f.stateIn(scope, SharingStarted.Eagerly, runBlocking { f.first() }) }

    /** Settings → Replies → Answer cards. Read before anything is drawn or sent; a phone that can't read it has none. */
    val answerCards: StateFlow<Boolean> = store.settings.map { it.answerCards }
        .let { f -> f.stateIn(scope, SharingStarted.Eagerly, runBlocking { f.first() }) }

    /** Settings → Replies → Suggest what to type next. As [answerCards]. */
    val suggestNext: StateFlow<Boolean> = store.settings.map { it.suggestNext }
        .let { f -> f.stateIn(scope, SharingStarted.Eagerly, runBlocking { f.first() }) }

    /** #132: which notices the owner wants, read before any is posted. A phone that can't read it posts them as before. */
    val notifyPrefs: StateFlow<app.talaria.notify.NotifyPrefs> = store.notifyPrefs.stateIn(scope, SharingStarted.Eagerly, runBlocking { store.notifyPrefsNow() })

    /** How the chat screens word an agent's errors: the screens' own words ([app.talaria.ui.ChatActions]). */
    val apiErrorWords: app.talaria.chat.ErrorWords = object : app.talaria.chat.ErrorWords {
        override fun text(agent: AgentConfig, e: app.talaria.api.ApiException) = app.talaria.ui.ChatActions.errorText(agent, e, Tailscale.off(context))
        override fun show(say: app.talaria.chat.Messages, agent: AgentConfig, e: app.talaria.api.ApiException) = app.talaria.ui.ChatActions.showError(context, say, agent, e)
    }

    private val keyCache = ConcurrentHashMap<String, String>()
    private val clientCache = ConcurrentHashMap<String, Pair<String, HermesClient>>()

    /** The client for an agent, rebuilt when its URL changes. The key is read lazily per request. One at a time: two threads must not each make one. */
    @Synchronized fun client(agentId: String): HermesClient? {
        val agent = agents.value.firstOrNull { it.id == agentId } ?: return null
        clientCache[agentId]?.let { (url, c) -> if (url == agent.baseUrl) return c }
        val base = HermesClient.parseBaseUrl(agent.baseUrl, allowCleartextLocalhost) ?: return null
        val boundUrl = agent.baseUrl
        // A key goes only to the address it was saved with: an old client left over after an edit sends none.
        val c = HermesClient(base, {
            val cacheKey = "$agentId|$boundUrl"
            keyCache[cacheKey] ?: runBlocking {
                store.apiKeyFor(agentId, boundUrl).also { k ->
                    // Saved for this very address, but the phone can't read it: a request without it would only come back as "rejected the key".
                    if (k == null && store.hasKey(agentId) && store.agentsNow().any { it.id == agentId && it.baseUrl == boundUrl })
                        throw app.talaria.api.ApiException(app.talaria.api.ApiException.Kind.Network, code = app.talaria.api.ApiException.KEY_UNREADABLE)
                }
            }?.also { keyCache[cacheKey] = it }
        }, http, onAnswer = { health.answered(agentId, it) })
        clientCache[agentId] = agent.baseUrl to c
        return c
    }

    /**
     * Forgets an agent: its address and key, and everything the phone keeps for its chats (in one write), its tasks and what
     * was attached for it. Tasks are let go first, so none saves its record again after. False: the
     * phone's storage couldn't be changed, so it is still listed with its drafts, kept replies and attachments (its tasks,
     * let go before that, are followed again at the next start).
     */
    suspend fun removeAgent(id: String): Boolean = try { removing(id); true } catch (_: java.io.IOException) { false }

    private suspend fun removing(id: String) {
        fun release() = runs.trackers.value.filter { it.state.value.agentId == id }.forEach { runs.release(it) }
        var theirs = attachedTo(id)
        release()
        theirs = (theirs + attachedTo(id)).distinct()
        release() // sent from another screen meanwhile
        // Forgotten here only once storage has, and nothing of it is written back meanwhile.
        // #118 review r1: its playbooks go with it in that write; their home-screen shortcuts are greyed once it has.
        val playbooks = try { store.playbooksNow().filter { it.agentId == id }.map { it.id } } catch (_: java.io.IOException) { emptyList() }
        theirs = theirs + drafts.forgetAgent(id) { keptReplies.forgetAgent(id) { deferredRows.forgetAgent(id) { added.forgetAgent(id) { openHelpers.forgetAgent(id) { store.removeAgent(id) } } } } }
        dropProjectBoxes()
        playbooks.forEach { app.talaria.chat.Playbooks.unpin(context, it) }
        app.talaria.notify.Notifier.cancelAgent(context, id)
        kotlinx.coroutines.withContext(cacheIo) { cache.sessions(id) }?.forEach { app.talaria.notify.Notifier.cancel(context, id, it.id) } // also those an older version posted without saying whose
        importer.free(theirs.distinct())
        helpers.forget("$id/")
        forgetKey(id)
        kotlinx.coroutines.withContext(cacheIo) { cache.forgetAgent(id) }
        sent.forgetAgent(id) // only now is it gone for one still on its way there
        kotlinx.coroutines.withTimeoutOrNull(2_000) { agents.first { l -> l.none { it.id == id } } } // only then is it known to be gone
        app.talaria.home.Shortcuts.agentRemoved(context, id) // after that: a list from before can't bring it back
    }

    fun forgetKey(agentId: String) {
        keyCache.keys.removeAll { it.startsWith("$agentId|") }
        clientCache.remove(agentId)
    }

    private val bootId = runCatching { android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT).toString() }.getOrElse { java.util.UUID.randomUUID().toString() }
    private val jobRuns = app.talaria.jobs.JobRuns(store, android.os.SystemClock::elapsedRealtime, bootId)
    private val jobsModels = HashMap<String, app.talaria.jobs.JobsModel>()
    /** #159: the job being written, whatever screen is in front. In memory only. */
    val jobForms = app.talaria.jobs.JobForms()
    /** #110: /branch, with its id kept across screens and restarts. */
    val forks = app.talaria.chat.Forks(store)

    /** One per agent and address for the whole app (main thread). A changed address or key gets a new one. */
    fun jobs(agentId: String): app.talaria.jobs.JobsModel? {
        val c = client(agentId) ?: return null
        jobsModels[agentId]?.let { if (it.client === c) return it }
        val url = agents.value.firstOrNull { it.id == agentId }?.baseUrl ?: return null
        return app.talaria.jobs.JobsModel(c, { agents.value.firstOrNull { it.id == agentId }?.name ?: "The agent" }, scope, jobRuns.at(url), current = { client(agentId) === c })
            .also { jobsModels[agentId] = it }
    }

    val foreground = MutableStateFlow(startsInFront)
    /** How often the app has come back to the screen. Counted from the start, so a screen opened later can't miss one. */
    val returns = MutableStateFlow(0)
    /**
     * The screen was left, but Android says the app is away only 1-2 s later (more on a slow phone). What happens in between is
     * said once it is away, or never if the owner is back first: then they see it. Tasks end on another thread: changed only under
     * [endedLeaving]'s lock, so none is lost and none stays behind for a later leaving.
     */
    @Volatile private var leaving = false
    private val endedLeaving = ArrayList<app.talaria.run.RunTracker>()
    fun leaving(now: Boolean) {
        if (leaving == now) return
        synchronized(endedLeaving) { leaving = now; if (!now) endedLeaving.clear() }
        if (!now) { runs.states.value.let { stopNotices(it); unsentNotices(it) } } // seen: not said when they leave later
    }
    /** By chat: what its screens share while its name, pin or model is being changed. */
    private val picks = java.util.concurrent.ConcurrentHashMap<String, app.talaria.chat.ChatPicks>()
    fun picksOf(agentId: String, sessionId: String): app.talaria.chat.ChatPicks = picks.getOrPut(app.talaria.data.chatKey(agentId, sessionId)) { app.talaria.chat.ChatPicks() }
    private val promptNoticed = HashSet<String>()
    /** The tasks from before Android closed the app are followed again: before that, one that isn't there may still be running. */
    internal val restored = kotlinx.coroutines.CompletableDeferred<Unit>()
    /** What the phone was told and what may have to be taken back: questions, unsent messages (by task), and the agents whose tasks it lost sight of. */
    private val asksSaid = HashSet<String>()
    private val unsentSaid = HashSet<String>()
    private val lostSaid = HashSet<String>()
    /** Away with no service: the tasks go on without the phone, as "Lost touch with …" says. */
    private val alone = MutableStateFlow(false)

    /** Android refused the service (or timed it out): not asked again, on every word a task streams, until the app is back in front. */
    @Volatile var serviceRefused = false

    /** Android ended the service, or wouldn't let it start: what it followed goes on without the phone. */
    fun serviceGone() { serviceRefused = true; keepAlive.value = false; scope.launch { onRunStates(runs.states.value) } }

    /** #132: helpers (by task and step) seen working in this process. Only those seen working can be said to have finished: a replay after a restart says nothing. */
    private val helpersWorking = HashSet<String>()

    // 1.11.1 review r1: what has run out of Collected also goes when the app comes back, not only at its start or on its screen.
    init { scope.launch { returns.collect { if (it > 0) try { collected.load() } catch (_: java.io.IOException) { } } } }
    /** 1.12.0 (#195): the tab Saved opens on: the last one the owner chose, also after the app was closed. Null until read: Notes. */
    private var tabUsed: app.talaria.ui.SavedTab? = null
    init { scope.launch { store.savedTab.first().let { name -> if (tabUsed == null) tabUsed = app.talaria.ui.SavedTab.entries.firstOrNull { it.name == name } } } }
    var savedTab: app.talaria.ui.SavedTab
        get() = tabUsed ?: app.talaria.ui.SavedTab.Notes
        set(tab) { if (tab != tabUsed) { tabUsed = tab; scope.launch { try { store.setSavedTab(tab.name) } catch (_: java.io.IOException) { } } } }
    /** #54: tasks whose agent was asked how busy it is (once per task, whichever screen shows it). */
    val busyLooked: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** A chat's record as an edit left it (agent id, record): every screen showing that chat takes it. */
    val sessionEdits = kotlinx.coroutines.flow.MutableSharedFlow<Pair<String, app.talaria.api.SessionDto>>(extraBufferCapacity = 16)
    /** Set while the foreground service keeps a run alive in the background (stage 3). */
    val keepAlive = MutableStateFlow(false)
    private val followAllowed = MutableStateFlow(startsInFront)

    /** Held while a message becomes a task: whether one runs already is looked at under it (SPEC 7.8: never two side by side in a chat). */
    val starting = kotlinx.coroutines.sync.Mutex()
    /** Runs follow their streams off the main thread; the UI observes their StateFlows. */
    val runScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> /* never crash the app over one run */ })
    val attached = app.talaria.attach.AttachStore(attachDir, cipher)
    /** 0.0.9: the pictures that were sent, for the chats to show. */
    val sent = app.talaria.attach.SentPictures(File(attachDir.parentFile, "sent"), attached, cipher, scope, gone = { a, s -> cache.gone(a, s) }).also { it.open() }
    val keptReplies = app.talaria.data.KeptReplies(store, scope)
    val deferredRows = app.talaria.data.DeferredRows(store, scope)
    /** #223: what was added to running tasks. */
    val added = app.talaria.data.AddedMessages(store, scope)
    /** #222: what is known of the helpers of the chats that were looked at. */
    val helpers = app.talaria.helpers.HelperWatch(::client)
    /** #222: those still at work when the app is closed. */
    val openHelpers = app.talaria.helpers.OpenHelpers(store, scope, ::client, helpers, away = { !foreground.value },
        isUp = { app.talaria.notify.Notifier.isUp(context, app.talaria.notify.Notifier.reportAbout(it.key)) }, tell = { s, end, words -> helpersEnded(s, end, words) })
    init { scope.launch { openHelpers.any.collect { if (it != null) app.talaria.notify.HelperJob.keep(context, it) } } }
    val runs = RunRegistry(runScope, store, ::client, followAllowed, timing = timing, agents = { agents.value }, visible = foreground, kept = keptReplies, deferred = deferredRows, added = added, locked = { locked }, attached = attached, sent = sent, bootNow = bootNow ?: { app.talaria.run.Boot(bootId, android.os.SystemClock.elapsedRealtime()) }, cards = { answerCards.value }, suggests = { suggestNext.value })
    val health = AgentHealth(::client, scope, tailscaleOff = { Tailscale.off(context) }, now = android.os.SystemClock::elapsedRealtime)
    /** #203: the network changed, or the app came back to the front. Away, nothing is asked: coming back asks. */
    private fun checkAgents() { if (foreground.value) health.checkAgain({ agents.value.map { it.id } }) { foreground.value } }
    internal var networks: Networks? = null
        private set
    private var reconnecting: kotlinx.coroutines.Job? = null
    /**
     * The phone's networks changed. Idle connections go at once. [lines]: open streams are taken up again as well, from the last
     * thing they gave, so nothing is lost or sent twice: once for one change, however often it is told (#203).
     */
    private suspend fun networkNews(lines: Boolean) {
        checkAgents()
        if (lines) { reconnecting?.cancel(); reconnecting = scope.launch { kotlinx.coroutines.delay(500); evictIdle(); runs.reconnectAll() } }
        evictIdle()
    }
    val models = app.talaria.chat.ModelCatalog(clients = ::client)
    /** #193: the unread chats and how their tasks ended, read as the app starts. */
    val news: StateFlow<app.talaria.data.News> = store.news.stateIn(scope, SharingStarted.Eagerly, app.talaria.data.News())
    init { runs.whyFailed = { s -> app.talaria.ui.chat.failedReason(s, agents.value.firstOrNull { it.id == s.agentId }?.name ?: "The agent") } }
    init { runs.turnIn = { a, s -> picksOf(a, s).firstTurn() } }
    init { runs.isDeleted = { a, s -> cache.gone(a, s) } }
    init { runs.providerOf = { a, m -> app.talaria.chat.ModelCatalog.providerFor(models.options.value[a], m) }; runs.loadModels = { a -> if (models.options.value[a] == null) models.load(a) }; runs.sendable = { a, c -> app.talaria.chat.ModelCatalog.sendable(models.options.value[a], c) } }
    val skills = app.talaria.chat.SkillCatalog(::client)

    /** The time since the phone started, which nobody can set (tests set their own). */
    internal var elapsed: () -> Long = { android.os.SystemClock.elapsedRealtime() }
    /** #132: when the app last left the screen ([elapsed]); null until it has been on screen and left. */
    @Volatile private var leftAtMs: Long? = null
    /** #132: how a notice of [kind] from [agentId] is to be given now ([app.talaria.notify.delivery]). */
    private fun deliver(kind: app.talaria.notify.NoticeKind, agentId: String) =
        app.talaria.notify.delivery(kind, agentId, notifyPrefs.value, leftAtMs?.let { elapsed() - it })

    /** OUT-2: whether a scheduled job's last run failed, looked at only while the app is in front and unlocked. */
    val failedJobs = app.talaria.jobs.FailedJobs(store, agents, ::client, { foreground.value && !locked.value }, { elapsed() }, bootId)

    val drafts = app.talaria.data.Drafts(store, scope, agentExists = { id -> agents.value.any { it.id == id } })
    /** WRITE-9: words that were removed, and their Undo. */
    val removals = app.talaria.chat.Removals(drafts, scope, shown = { box -> looking.any { (screen, key) -> key == box && (screen as? app.talaria.chat.ChatModel)?.wordsBack() == true } })

    val importer = app.talaria.attach.Importer(context, scope, attached, drafts).also { it.onAttached = ::noteAttached }

    /** Once for each agent, with its own name. */
    private fun noteAttached(agentId: String) {
        val a = agents.value.firstOrNull { it.id == agentId } ?: return
        scope.launch {
            var first = false
            try { store.updateSettings { s -> first = agentId !in s.attachNoted; s.copy(attachNoted = s.attachNoted + agentId) } } catch (_: java.io.IOException) { } // a full phone: said again next time
            if (first) importer.say("${a.name} may remember what you attach.")
        }
    }

    /** What is attached to the unsent messages of a chat or an agent that is going. Ask before they are forgotten, [Importer.free] it after. */
    fun attachedTo(agentId: String, sessionId: String? = null): List<app.talaria.attach.Attached> {
        val key = sessionId?.let { app.talaria.data.chatKey(agentId, it) }
        return (if (key != null) drafts.files(key) else drafts.filesOfAgent(agentId)) +
            runs.trackers.value.map { it.state.value }.filter { it.agentId == agentId && (sessionId == null || it.sessionId == sessionId) }.flatMap { it.files }
    }

    /** The list has been read: chats with more messages than when the app last saw them, and none of its own doing, are unread (#39). */
    fun counted(agentId: String, sessions: List<app.talaria.api.SessionDto>): kotlinx.coroutines.Job {
        val counts = sessions.mapNotNull { s -> s.message_count?.let { app.talaria.data.chatKey(agentId, s.id) to it } }.toMap()
        // Asked when it is written (on this thread): a chat opened meanwhile is the owner's to see, not news.
        val quiet = { k: String -> runs.isShown(k) || runs.trackers.value.any { t -> t.state.value.let { s -> !s.sendFailed && s.agentId == agentId && s.sessionId != null && app.talaria.data.chatKey(agentId, s.sessionId) == k } } }
        return scope.launch { try { store.noteCounts(counts, quiet) } catch (_: java.io.IOException) { } }
    }
    /**
     * The chats being looked at, by the screen that draws them: from the moment that has found out what is new in it. Drawn alone isn't enough:
     * back in the app a notice may be taking the owner to another chat, and one just left is still drawn until the next frame, while its own reading goes on.
     */
    val looking = java.util.concurrent.ConcurrentHashMap<Any, String>()
    /** The chat was on screen with this many messages. Its reply merged while the app is away or locked is counted, but not read yet: [lookedAt]. */
    fun seen(agentId: String, sessionId: String, count: Int?) {
        count ?: return
        val key = app.talaria.data.chatKey(agentId, sessionId)
        scope.launch { try { store.noteCounts(mapOf(key to count), { true }, seen = foreground.value && !locked.value && !goingElsewhere() && looking.containsValue(key)) } catch (_: java.io.IOException) { } }
    }

    /** A chat to open (from a notification tap): (agentId, sessionId). The UI consumes and clears it. */
    val openRequest = MutableStateFlow<OpenRequest?>(null)
    /** 1.10.0: the working notice for several tasks was tapped: the sheet of all of them, once unlocked. The UI consumes and clears it. */
    val tasksRequest = MutableStateFlow<Any?>(null)
    /** The sheet of all tasks is over what is on screen: the chat under it isn't being looked at. */
    val tasksOpen = MutableStateFlow(false)
    /** #118: a playbook's launcher shortcut was tapped (its id): its form on a new chat, once unlocked. The UI consumes and clears it. */
    val playbookRequest = MutableStateFlow<String?>(null)
    /** #159: "New chat with …" on the app's icon was tapped: that new chat, once unlocked. The UI consumes and clears it. */
    val newChatRequest = MutableStateFlow<app.talaria.home.Shortcuts.NewChat?>(null)
    /** Text another app shared. It waits here until the owner has unlocked the app and chosen an agent, or dismissed it. */
    val shared = MutableStateFlow<SharedText?>(null)
    /** 1.11.1 (#118): the Capture tile was tapped: Collected, ready to type, once unlocked. The UI consumes and clears it. */
    val captureRequest = MutableStateFlow<Any?>(null)
    /** OUT-4: the widget or the tasks tile was tapped: what it announces, once unlocked. The UI consumes and clears it. */
    val homeRequest = MutableStateFlow<app.talaria.home.HomeSurfaces.Tap?>(null)
    /** One tap on a notification. Two taps on the same chat are never equal, so the second isn't taken for the first. */
    class OpenRequest(val agentId: String, val sessionId: String)

    /** A tap on a notice, a tile or a shortcut, or a share, is about to show something else than the chat left open, or the tasks sheet is over it. */
    fun goingElsewhere(): Boolean = tasksOpen.value || openRequest.value != null || tasksRequest.value != null || playbookRequest.value != null || newChatRequest.value != null || shared.value != null || captureRequest.value != null || homeRequest.value != null
    val elsewhere: kotlinx.coroutines.flow.Flow<Boolean> =
        kotlinx.coroutines.flow.combine(listOf(openRequest, tasksRequest, tasksOpen, playbookRequest, newChatRequest, shared, captureRequest, homeRequest)) { goingElsewhere() }

    /** App lock (§9): [locked] is true while the app's content must be hidden. */
    val lock = AppLock(store.settings, scope, active = observeProcess)
    val locked: MutableStateFlow<Boolean> get() = lock.locked
    /** The phone can't authenticate (no screen lock set): the lock screen explains how to fix it. */
    val lockProblem = MutableStateFlow(false)

    /** 1.11.1 (#118): the home-screen widget and the Quick Settings tile, from the tasks the app follows and its unread chats. */
    val home = app.talaria.home.HomeSurfaces(context, scope,
        // A task nobody follows is one to check, whether it was given up or Android ended the service: as [lostNotices].
        kotlinx.coroutines.flow.combine(runs.quietStates, alone) { l, gone -> if (gone) l.map { if (it.runId != null) it.copy(parked = true) else it } else l }, store.unread, agents, store.settings, draw = observeProcess)

    /** Counts up when what notices may show has changed: the service posts its own again. */
    val noticesChanged = MutableStateFlow(0)

    /** The chat is on screen, with the app in front and unlocked: what the phone said of it has been seen. */
    fun lookedAt(agentId: String, sessionId: String) {
        app.talaria.notify.Notifier.cancel(context, agentId, sessionId)
        val key = app.talaria.data.chatKey(agentId, sessionId)
        scope.launch { try { if (key in store.unread.first()) store.setUnread(key, false) } catch (_: java.io.IOException) { } }
    }

    private val noticed = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    /** One notice per task's end, however often it is seen to end. */
    private fun claimNotice(key: String): Boolean = synchronized(noticed) {
        noticed.add(key).also { if (noticed.size > 500) noticed.remove(noticed.first()) }
    }

    fun chatTitle(agentId: String, sessionId: String?, fallback: String): String =
        knownName(agentId, sessionId) ?: app.talaria.ui.common.firstWords(fallback).ifBlank { "Your chat" }

    private fun knownName(agentId: String, sessionId: String?): String? = sessionId?.let { nameIn(cache.knownSessions(agentId), it) }
    private fun nameIn(chats: List<app.talaria.api.SessionDto>?, id: String): String? =
        chats?.firstOrNull { it.id == id }?.let { it.title?.takeIf { t -> t.isNotBlank() } ?: it.preview?.let { p -> app.talaria.ui.common.firstWords(p) }?.ifBlank { null } }

    /** #222: the name a chat has now; without a title, and not in the saved list either, its first words, which Hermes gives only in its listing. Null: it didn't say. */
    private suspend fun nameNow(agentId: String, sessionId: String): String? = kotlinx.coroutines.withTimeoutOrNull(10_000) {
        val client = client(agentId) ?: return@withTimeoutOrNull null
        try { client.getSession(sessionId).title?.ifBlank { null } ?: knownName(agentId, sessionId) ?: nameIn(client.listSessions(0).data, sessionId) } catch (_: app.talaria.api.ApiException) { null }
    }

    /** OUT-1: a notice's title starts with the state: the phone cuts off the end, so that is the chat's name. */
    private fun titled(state: String, agentId: String, sessionId: String?, fallback: String) = "$state · ${chatTitle(agentId, sessionId, fallback)}"
    /** Its second line starts with the agent: ":" before the agent's own words, " · " before the app's. */
    private fun agentSays(agentId: String, words: String?) = nameOf(agentId) + if (words.isNullOrBlank()) "" else ": $words"
    private fun about(agentId: String, words: String) = "${nameOf(agentId)} · $words"
    private fun nameOf(agentId: String) = agents.value.firstOrNull { it.id == agentId }?.name ?: "The agent"

    /**
     * What the working notice shows (§8), as the service counts working: a task parked or after a restart waits for the
     * owner, not the agent. One task: its state and chat, then the agent and its step (in the chat's own words), and Stop.
     * Several: how many need the owner and how many work, with the oldest one's clock. With app lock on, [Notifier.Working.shown] keeps it generic.
     */
    fun working(): app.talaria.notify.Notifier.Working {
        val retrying = runs.trackers.value.filter { it.isRetryingCompression }.mapTo(HashSet()) { it.localId }
        val live = runs.states.value.filter {
            it.outcome == null && !it.sendFailed &&
                (it.runId != null || it.error is app.talaria.run.RunError.Compressing || it.localId in retrying) &&
                !it.parked && it.phase != app.talaria.run.RunPhase.Unknown
        }
        val names = live.mapNotNull { r -> agents.value.firstOrNull { it.id == r.agentId }?.name }.distinct()
        val first = live.firstOrNull()
        val oldest = live.filter { it.startedAtMs > 0 }.minOfOrNull { it.startedAtMs } ?: 0
        // No task at work yet, or not any more, but the service still runs for one: being sent, or its reply being fetched.
        if (live.isEmpty()) runs.states.value.firstOrNull { pending(it) }?.let { s ->
            val name = agents.value.firstOrNull { it.id == s.agentId }?.name ?: return@let
            return app.talaria.notify.Notifier.Working(
                if (s.outcome == null) "Sending to $name…" else "Getting the reply from $name…",
                "$name is restarting".takeIf { s.outcome == null && s.error is app.talaria.run.RunError.Restarting }, s.startedAtMs, s.agentId, s.sessionId)
        }
        return when {
            names.isEmpty() || first == null -> app.talaria.notify.Notifier.Working("Talaria")
            // 1.10.0: a tap shows all of them, not the first one's chat.
            // OUT-5, CMP-5: in the words of the bar and the sheet it opens. Changes only as a task starts or stops waiting, or ends.
            live.size > 1 -> live.filter { app.talaria.run.asksOwner(it) }.let { asking ->
                app.talaria.notify.Notifier.Working(app.talaria.ui.common.tasksWords(live), asking.singleOrNull()?.let { "${chatTitle(it.agentId, it.sessionId, it.userText)} is waiting" },
                    startedAtMs = oldest, tasks = true, needsYou = asking.isNotEmpty())
            }
            else -> {
                val title = chatTitle(first.agentId, first.sessionId, first.userText) // #56: which chat (from memory: no disk on every word)
                val isCompressing = first.error is app.talaria.run.RunError.Compressing || (first.runId == null && first.localId in retrying)
                val asks = app.talaria.run.asksOwner(first)
                val waited = !asks && app.talaria.run.waitsForOwner(first) // when the connection was lost: not working either
                val state = if (asks) app.talaria.run.askWords(first) else if (waited) "Reconnecting" else if (first.stopping) "Stopping" else "Working"
                val step = if (asks) "${names.first()} is waiting for you" else if (waited) "${names.first()} was waiting for you" else if (first.stopping) names.first()
                    else app.talaria.notify.shortened(names.first() + " · " + if (isCompressing) "Shortening this chat…" else app.talaria.ui.chat.liveLineText(first), 80)
                val address = runs.trackers.value.firstOrNull { it.localId == first.localId }?.address
                val stop = if (address != null && first.sessionId != null && !first.stopping) {
                    if (isCompressing) app.talaria.notify.Notifier.Stop(address, first.runId.orEmpty(), title, localId = first.localId, cancel = true)
                    else first.runId?.let { app.talaria.notify.Notifier.Stop(address, it, title, localId = first.localId) }
                } else null
                app.talaria.notify.Notifier.Working("$state · $title", step, oldest, first.agentId, first.sessionId, stop, needsYou = asks)
            }
        }
    }

    init {
        // Warm decrypted keys off the main thread so requests never block on DataStore.
        scope.launch(Dispatchers.IO) {
            agents.collect { list -> list.forEach { a -> val k = "${a.id}|${a.baseUrl}"; if (!keyCache.containsKey(k)) store.apiKeyFor(a.id, a.baseUrl)?.let { keyCache[k] = it } } }
        }
        val started = System.currentTimeMillis()
        scope.launch {
            kotlinx.coroutines.withContext(cacheIo) { agents.value.forEach { cache.sessions(it.id) } } // the chats' titles, for restored tasks' notices too
            runs.restore()
            restored.complete(Unit)
            noticesFromBefore()
        }
        scope.launch(Dispatchers.IO) {
            // Left over from a kill: what no draft and no message refers to, both seen at one moment.
            runCatching { attached.sweep(store.attachedIds(), started - 2_000) }
            runCatching { sent.onlyOf(store::agentIdsOrNull) } // killed while one was removed
            runCatching { sent.sweep(store.attachedIds(), started - 2_000) }
            runCatching { context.noBackupFilesDir.listFiles()?.filter { it.name.startsWith("pdf") && it.name.endsWith(".tmp") && it.lastModified() < started - 60_000 }?.forEach { it.delete() } }
            runCatching { app.talaria.attach.CameraFiles.sweep(context.cacheDir, started) } // never a photo the camera hasn't answered yet (1.11.1 r2)
        }
        scope.launch(Dispatchers.IO) { runCatching { cache.cleanOldCopies() } }
        // The parked lock-screen push is gone (1.8.26): what an older version saved for it goes too.
        scope.launch(Dispatchers.IO) {
            runCatching { store.forgetPush() }
            // and what the push library kept itself, as far as it is the app's own files
            runCatching { File(context.dataDir, "shared_prefs").listFiles()?.filter { "unifiedpush" in it.name.lowercase() }?.forEach { context.deleteSharedPreferences(it.nameWithoutExtension) } }
        }
        lock.onTurnedOn = { app.talaria.notify.Notifier.cancelAll(context); promptNoticed.clear(); asksSaid.clear(); noticesChanged.value += 1 } // what still waits is said again, without the titles
        runs.onUndelivered = ::settleAddition
        if (observeProcess) {
            app.talaria.notify.Notifier.channels(context)
            runs.onSettled = { t -> onRunSettled(t) }
            scope.launch { runs.states.collect { onRunStates(it) } }
            scope.launch(Dispatchers.Default) { app.talaria.home.Shortcuts.follow(context, agents, store.agentUses, store.settings.map { it.appLock }, foreground) }
        }
        scope.launch {
            var away = false; var shown = false
            foreground.collect {
                if (!it && shown) leftAtMs = elapsed()
                updateFollow()
                if (observeProcess) { if (it) serviceRefused = false; onRunStates(runs.states.value) }
                if (!it) { away = shown; val ended = synchronized(endedLeaving) { endedLeaving.toList().also { endedLeaving.clear() } }; ended.forEach { t -> runs.endedUnseen(t); onRunSettled(t) }; return@collect }
                shown = true
                // After real time away the connections may be silently dead: gone before anything asks over them, then the streams are taken up again.
                if (observeProcess) { if (away && leftAtMs?.let { t -> elapsed() - t > 20_000 } == true) { evictIdle(); runs.reconnectAll() } else runs.kickAll() }
                if (away) { away = false; returns.value += 1; checkAgents() }
            }
        }
        scope.launch { keepAlive.collect { updateFollow() } }
        if (observeProcess) {
            ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) { foreground.value = true }
                override fun onStop(owner: LifecycleOwner) { foreground.value = false }
            })
            val cm = context.getSystemService(ConnectivityManager::class.java)
            networks = cm?.let { Networks(it) { lines -> scope.launch { networkNews(lines) } } }
            scope.coroutineContext[kotlinx.coroutines.Job]?.invokeOnCompletion { networks?.stop() }
        }
    }

    /** After sleep or a network change pooled sockets are dead: drop them so the next call starts fresh. Never on the main thread: closing one there fails, and the rest stay. */
    private suspend fun evictIdle() = kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { http.connectionPool.evictAll() }; Unit }

    private fun updateFollow() { if (foreground.value || keepAlive.value) onlyChecking = false; followAllowed.value = foreground.value || keepAlive.value }

    /** Starts the foreground service for live runs, posts "needs you" notices while backgrounded. */
    private fun onRunStates(states: List<app.talaria.run.RunUi>) {
        val live = states.filter { it.outcome == null && !it.sendFailed && it.runId != null }
        if (startsService(states, keepAlive = keepAlive.value, refused = serviceRefused) && !app.talaria.notify.RunService.start(context)) serviceRefused = true
        val helpersDone = helpersDone(states) // also while in front: a helper seen working then can finish once the app is away
        takeBackAsks(states)
        joinedAsks(states)
        unsentNotices(states)
        lostNotices(states)
        stopNotices(states)
        if (foreground.value) return
        for (s in states.filter { it.phase == app.talaria.run.RunPhase.Unknown }) {
            val sid = s.sessionId ?: continue
            if (!promptNoticed.add(s.localId + "|unknown")) continue
            if (deliver(app.talaria.notify.NoticeKind.Trouble, s.agentId) == app.talaria.notify.Delivery.Skip) continue
            app.talaria.notify.Notifier.notice(context, app.talaria.notify.Notifier.CH_ATTENTION,
                titled("Agent restarted", s.agentId, sid, s.userText), about(s.agentId, "Open the chat to go on."), s.agentId, sid)
        }
        for (s in live) {
            val sid = s.sessionId ?: continue
            val p = s.prompts.firstOrNull() ?: continue
            if (!promptNoticed.add(s.localId + "|" + p.id + "|" + p.generation)) continue
            if (deliver(app.talaria.notify.NoticeKind.Ask, s.agentId) == app.talaria.notify.Delivery.Skip) continue // never said later either
            val title = chatTitle(s.agentId, sid, s.userText)
            val tracker = runs.trackers.value.firstOrNull { it.localId == s.localId }
            val line = titled(if (p.kind == app.talaria.api.Prompt.Kind.Approval) "Needs your approval" else "Has a question", s.agentId, sid, s.userText)
            val countdown = if (p.kind == app.talaria.api.Prompt.Kind.Approval) {
                val est = agents.value.firstOrNull { it.id == s.agentId }?.approvalTimeoutMinutes ?: app.talaria.api.DEFAULT_APPROVAL_TIMEOUT_MINUTES
                p.approvalDeadline(est)?.let { d ->
                    // Same monotonic elapsedRealtime clock as Prompt.observedElapsedMs (tracker.elapsedMs() is authoritative).
                    val rem = d.atElapsedMs - (tracker?.elapsedMs() ?: elapsed())
                    if (rem > 0) app.talaria.notify.Notifier.Countdown(rem, estimated = d.estimated) else null
                }
            } else null
            asksSaid.add(askKey(s.localId, p)); joined.remove(askKey(s.localId, p))
            // Confirmed-deadline approvals use a prompt-unique tag so their Android auto-timeout can never cancel a later notice on the chat's default slot.
            val askTag = if (countdown != null && !countdown.estimated) app.talaria.notify.Notifier.approvalTag(p.id, p.generation) else null
            app.talaria.notify.Notifier.notice(context, app.talaria.notify.Notifier.CH_ATTENTION, line, agentSays(s.agentId, if (p.kind == app.talaria.api.Prompt.Kind.Approval) app.talaria.notify.shortened(p.command.ifBlank { p.description }) else app.talaria.run.QuestionText.question(p)), s.agentId, sid,
                // Only a prompt with a number can be named exactly. Without one there is no Deny.
                deny = if (p.kind == app.talaria.api.Prompt.Kind.Approval && p.generation != null && s.runId != null && "deny" in p.choices) tracker?.address?.let { app.talaria.notify.Notifier.Deny(it, s.runId, p.id, p.generation, title, askKey(s.localId, p)) } else null,
                tag = askTag,
                countdown = countdown, about = askKey(s.localId, p),
                // #159: one question on its own can be answered there; with more waiting, the chat shows which comes first.
                answer = if (s.prompts.size == 1) app.talaria.notify.answerable(p, tracker?.address, s.runId, askKey(s.localId, p), title) else null)
        }
        helperNotices(helpersDone)
    }

    private fun stopNotices(states: List<app.talaria.run.RunUi>) {
        if (leaving && foreground.value) return // as for unsent messages
        for (s in states) { // the chat's log says so too
            if (s.outcome != null || s.sendFailed || s.runId == null || !s.stopUndone || !promptNoticed.add(s.localId + "|stop")) continue
            sayStop(s.localId, ends = false) { // it goes on: its end isn't that tap's doing
                val sid = s.sessionId
                // With the app open the chat says it: only "Stopping it." goes, which isn't true any more.
                if (foreground.value || sid == null) app.talaria.notify.Notifier.withdraw(context, about = app.talaria.notify.Notifier.stopAbout(s.localId))
                else app.talaria.notify.Notifier.notice(context, app.talaria.notify.Notifier.CH_DONE, titled("Stop didn't go through", s.agentId, sid, s.userText), about(s.agentId, "Open the chat to try again."),
                    s.agentId, sid, tag = app.talaria.notify.Notifier.stoppedTag(s.localId), plain = app.talaria.notify.Notifier.Plain.NeedsYou)
            }
        }
    }

    /**
     * OUT-10: the tasks stopped from their notice whose end is still to be said, and whether it has come. One tap, one notice: the
     * end takes the place of "Stopping it.", which never comes after it. Tasks end on another thread: only with its own lock held.
     */
    private val stopTaps = LinkedHashMap<String, Boolean>()
    internal fun stopTapped(localId: String) { synchronized(stopTaps) { stopTaps.getOrPut(localId) { false }; if (stopTaps.size > 50) stopTaps.remove(stopTaps.keys.first()) } }
    /** Says ([say]) what became of that tap, unless the task has ended since. [ends]: its end is still to come, in this one's place. */
    internal fun sayStop(localId: String?, ends: Boolean, say: () -> Unit) {
        synchronized(stopTaps) {
            if (localId != null && stopTaps[localId] == true) return
            if (!ends && localId != null) stopTaps.remove(localId)
            say()
        }
    }

    private fun askKey(localId: String, p: app.talaria.api.Prompt) = "$localId|${p.id}|${p.generation}"

    /** Android may have started the app just for a Deny: what it is about, read again, isn't said again with a sound meanwhile. */
    internal fun denyingFromNotice(about: String) { promptNoticed.add(about) }

    /** #159: the questions answered from their notice since the app started. */
    private val answeredFromNotice = HashSet<String>()
    /**
     * An answer was given on the notice about [about]. False: a second one (a double tap, or two of its buttons), so it isn't sent.
     * The question has been said: it isn't again when its task is read for this, after Android closed the app.
     */
    internal fun answeringFromNotice(about: String): Boolean { promptNoticed.add(about); asksSaid.add(about); return answeredFromNotice.add(about) }

    private val joined = HashSet<String>()
    /** #159: another prompt came while a question waits: its notice can't be answered on any more, it only opens the chat, which shows both. */
    private fun joinedAsks(states: List<app.talaria.run.RunUi>) {
        for (s in states) if (s.outcome == null && s.prompts.size > 1) for (p in s.prompts) {
            val k = askKey(s.localId, p)
            if (p.kind != app.talaria.api.Prompt.Kind.Clarify || !joined.add(k) || !app.talaria.notify.Notifier.answerable(context, k)) continue
            app.talaria.notify.Notifier.notice(context, app.talaria.notify.Notifier.CH_ATTENTION, titled("Has a question", s.agentId, s.sessionId, s.userText),
                agentSays(s.agentId, app.talaria.run.QuestionText.question(p)), s.agentId, s.sessionId ?: continue, quiet = true, about = k)
        }
    }

    /** A question answered elsewhere, or whose task is over, asks for nobody any more: its notice goes, what came in its place stays. */
    private fun takeBackAsks(states: List<app.talaria.run.RunUi>) {
        if (asksSaid.isEmpty()) return
        val open = states.filter { it.outcome == null }.flatMap { s -> s.prompts.map { askKey(s.localId, it) } }
        // Asked before Android closed the app, and its task not read again so far: it may still be open.
        val unread = states.filter { it.outcome == null && !it.hadPrompt }.map { it.localId + "|" }
        for (k in asksSaid - open.toSet()) { if (unread.any { k.startsWith(it) }) continue; asksSaid.remove(k); app.talaria.notify.Notifier.withdraw(context, about = k) }
    }

    /**
     * Notices still up from before Android closed the app are this one's to take back too, by the same rules. Only once the
     * tasks are followed again: until then an unsent message looks like one that is gone.
     */
    private suspend fun noticesFromBefore() {
        runs.states.first { l -> runs.trackers.value.all { t -> l.any { it.localId == t.localId } } }
        for (about in app.talaria.notify.Notifier.abouts(context)) when {
            about.startsWith("lost|") -> lostSaid += about.removePrefix("lost|")
            about.startsWith("unsent|") -> unsentSaid += about.removePrefix("unsent|")
            // OUT-10: the end of a task that is still followed takes its place ([onRunSettled]); of any other none comes.
            about.startsWith("stop|") -> if (runs.states.value.none { app.talaria.notify.Notifier.stopAbout(it.localId) == about && it.outcome == null }) app.talaria.notify.Notifier.withdraw(context, about = about)
            about.startsWith("${app.talaria.notify.Notifier.REPORT}|") -> { } // goes when its chat is seen
            else -> asksSaid += about
        }
        runs.states.value.let { takeBackAsks(it); unsentNotices(it); lostNotices(it) }
    }

    /** A message that failed to go out while nobody was looking. Said once; sent again, taken back or thrown away, the notice goes. */
    private fun unsentNotices(states: List<app.talaria.run.RunUi>) {
        val failed = states.filter { it.sendFailed }
        for (id in unsentSaid - failed.map { it.localId }.toSet()) { unsentSaid.remove(id); app.talaria.notify.Notifier.withdraw(context, about = "unsent|$id") }
        if (leaving && foreground.value) return // looked at again once the app is away, or the owner back
        for (s in failed) {
            if (runs.trackers.value.firstOrNull { it.localId == s.localId }?.justFailed != true || !unsentSaid.add(s.localId)) continue
            if (foreground.value || deliver(app.talaria.notify.NoticeKind.Trouble, s.agentId) == app.talaria.notify.Delivery.Skip) continue
            // A new chat isn't on the agent yet: there is only the app to open.
            val open = if (s.sessionId != null) "Open the chat" else "Open Talaria"
            app.talaria.notify.Notifier.notice(context, app.talaria.notify.Notifier.CH_ATTENTION,
                titled(if (s.maybe) "Message may not have arrived" else "Message not sent", s.agentId, s.sessionId, s.userText),
                about(s.agentId, if (s.maybe) "$open to check." else "$open to try again."), s.agentId, s.sessionId, tag = app.talaria.notify.Notifier.UNSENT, about = "unsent|${s.localId}")
        }
    }

    /**
     * Tasks the phone stopped following while away: given up after a long time without the agent, or Android ended the service.
     * Said once for each agent, without sound, until the app is back in front or they are followed again.
     */
    private fun lostNotices(states: List<app.talaria.run.RunUi>) {
        val alone = !foreground.value && serviceRefused && !keepAlive.value
        this.alone.value = alone
        if (onlyChecking) return
        val lost = if (foreground.value) emptySet() else states.filter {
            // One that waits for an answer has said so already, and one of a restarted agent has its own notice.
            it.outcome == null && !it.sendFailed && it.runId != null && it.prompts.isEmpty() && it.phase != app.talaria.run.RunPhase.Unknown && (it.parked || alone)
        }.map { it.agentId }.toSet()
        for (a in lostSaid - lost) { lostSaid.remove(a); app.talaria.notify.Notifier.withdraw(context, about = "lost|$a") }
        for (a in lost) {
            val name = agents.value.firstOrNull { it.id == a }?.name ?: continue
            if (!lostSaid.add(a) || deliver(app.talaria.notify.NoticeKind.Trouble, a) == app.talaria.notify.Delivery.Skip) continue
            app.talaria.notify.Notifier.notice(context, app.talaria.notify.Notifier.CH_DONE, "Lost touch with $name", "It may still be working. Open Talaria to check.", a, null,
                tag = app.talaria.notify.Notifier.LOST, quiet = true, about = "lost|$a")
        }
    }

    /**
     * [s]'s end says which words didn't reach it. If they are the one addition to it that only "may have been added", now it's certain.
     * Only that end tells: what is saved for the chat waits there from any task. An end that wasn't seen through (the app was closed) leaves the notice.
     * Looked at when it ends, and when an answer that was still awaited then turns out lost: whichever is later finds both.
     */
    fun settleAddition(s: app.talaria.run.RunUi) {
        if (!s.synced) return // its end is still to come
        val back = s.pendingSteer?.trim() ?: return; val key = app.talaria.data.chatKey(s.agentId, s.sessionId ?: return)
        scope.launch {
            drafts.loaded()
            drafts.maybeAdded(key).filter { it.task == s.localId && it.words.trim() == back }.singleOrNull()?.let { drafts.dropAddition(key, it.id) }
        }
    }

    /** "Done · {chat title}" when a run ends while you're elsewhere (§8). */
    private fun onRunSettled(t: app.talaria.run.RunTracker) {
        val s = t.state.value
        val sid = s.sessionId ?: return
        // #222: the helpers it sent off. Its newest rows may not go back to that step (long ago, or summarised away meanwhile), or couldn't be read.
        s.transcript.orEmpty().let { rows ->
            val ended = app.talaria.history.HelperRows.ended(rows); val sent = app.talaria.history.HelperRows.sent(rows); val since = s.startedAtMs / 1000.0 - 30
            val all = s.log.count { it is app.talaria.run.LogItem.Tool && app.talaria.history.HelperRows.sendsOff(it) }
            openHelpers.ended(s.agentId, sid, sent.filterNot { it.over(ended) }, since.takeIf { all > sent.count { (it.sentAt ?: 0.0) >= since } }, all)
        }
        app.talaria.notify.Notifier.withdraw(context, prefix = "${s.localId}|") // its questions are over, also one asked before a restart of the app
        synchronized(stopTaps) {
            val stop = app.talaria.notify.Notifier.stopAbout(s.localId)
            val tapped = s.localId in stopTaps || app.talaria.notify.Notifier.isUp(context, stop) // up: tapped before Android closed the app
            if (tapped) stopTaps[s.localId] = true
            if (!sayEnd(t, s, sid, tapped)) app.talaria.notify.Notifier.withdraw(context, about = stop)
        }
    }

    /** [tapped]: it was stopped from its notice, so its end is said there, always, and quietly if it did stop. False: nothing was said. */
    private fun sayEnd(t: app.talaria.run.RunTracker, s: app.talaria.run.RunUi, sid: String, tapped: Boolean): Boolean {
        if (app.talaria.notify.gone(this, s.agentId, sid)) return false // deleted as it ended
        if (synchronized(endedLeaving) { foreground.value.also { if (it && leaving) endedLeaving += t } }) return false // the chat (or the list) shows it; no need to buzz
        if (t.suppressNotice) return false // #181: user cancelled a pending compression retry
        if (!claimNotice("run|${s.runId ?: s.localId}")) return false
        val state = when {
            s.expired -> "Finished" // we didn't see how it ended; the chat shows the real result
            s.outcome == app.talaria.run.RunPhase.Cancelled -> "Stopped"
            // An empty reply has a failure's card in the chat, and says so in the list.
            s.outcome == app.talaria.run.RunPhase.Done && s.error !is app.talaria.run.RunError.Failed -> "Done"
            else -> "Couldn't finish"
        }
        val failed = state == "Couldn't finish"
        val how = deliver(if (failed) app.talaria.notify.NoticeKind.Trouble else app.talaria.notify.NoticeKind.Reply, s.agentId)
        if (how == app.talaria.notify.Delivery.Skip && !tapped) return false
        val quiet = how != app.talaria.notify.Delivery.Post || (tapped && state == "Stopped")
        // Another task of the chat waits for the owner: its approval or question is said once only, so this goes beside it.
        val asks = runs.trackers.value.any { o -> o.localId != s.localId && o.state.value.let { it.agentId == s.agentId && it.sessionId == sid && it.outcome == null && it.prompts.isNotEmpty() } }
        val tag = if (tapped) app.talaria.notify.Notifier.stoppedTag(s.localId) else if (asks) app.talaria.notify.Notifier.ENDED else null
        if (tag == null) app.talaria.notify.Notifier.cancelEnded(context, s.agentId, sid)
        // CMP-1: by Hermes's own word on the step. A task that failed, by an empty reply too, says that instead.
        // The same as its row in the list says (#145).
        val missed = if (failed) null else app.talaria.run.endingOf(s, 0) { null }.takeIf { it.missed }?.let { if (it.approvals > 0) "approval" else "question" }
        if (missed != null) {
            app.talaria.notify.Notifier.notice(context, app.talaria.notify.Notifier.CH_DONE, chatTitle(s.agentId, sid, s.userText), agentSays(s.agentId, "finished, but missed your $missed"), s.agentId, sid, tag = tag, quiet = quiet, plain = app.talaria.notify.Notifier.Plain.Finished)
            return true
        }
        val preview = app.talaria.notify.finishedPreview(app.talaria.history.AnswerCards.plain(s.finalText, answerCards.value))
        app.talaria.notify.Notifier.notice(context, app.talaria.notify.Notifier.CH_DONE, titled(state, s.agentId, sid, s.userText), if (failed) failedSays(s, preview) else agentSays(s.agentId, preview), s.agentId, sid, tag = tag, quiet = quiet,
            plain = when (state) { "Done" -> app.talaria.notify.Notifier.Plain.Finished; "Couldn't finish" -> app.talaria.notify.Notifier.Plain.Failed; else -> app.talaria.notify.Notifier.Plain.Update })
        return true
    }

    /** OUT-6: "{agent}: {why}", why in the words of its card in the chat, then the start of a reply on a line of its own. */
    private fun failedSays(s: app.talaria.run.RunUi, preview: String?): String {
        val name = nameOf(s.agentId)
        val why = app.talaria.ui.chat.failureLine(s.error, name, app.talaria.chat.ModelCatalog.limitOf(s, models.options.value[s.agentId])) ?: return agentSays(s.agentId, preview)
        // "Homelab is signed out of its model" names the agent already.
        return (if (why.startsWith("$name ")) why else agentSays(s.agentId, why)) + preview?.let { "\n$it" }.orEmpty()
    }

    /** #222: Android started the app only to look at helpers: nobody followed its tasks, so nothing new is known of them, and nothing is said of them at each such time. */
    @Volatile private var onlyChecking = false
    internal fun wokenToCheck() { onlyChecking = leftAtMs == null && !foreground.value && !keepAlive.value }

    /** #222: one look at the open helpers with the app closed, once it knows its chats' titles and whether notices may show them. */
    internal suspend fun checkHelpers() { restored.await(); lock.known.first { it }; openHelpers.check() }

    /** #222: what became of helpers after their chat's reply. The chat is unread, also with these notices off; an end is never said to have gone well. */
    private suspend fun helpersEnded(s: app.talaria.helpers.OpenStep, end: app.talaria.helpers.StepEnd, words: String?) {
        if (app.talaria.notify.gone(this, s.agent, s.chat)) return
        val key = app.talaria.data.chatKey(s.agent, s.chat)
        if (!runs.endedOffTheList(key)) try { store.setUnread(key, true) } catch (_: java.io.IOException) { }
        val how = deliver(app.talaria.notify.NoticeKind.Reply, s.agent)
        if (how == app.talaria.notify.Delivery.Skip) return
        val (state, text) = when (end) {
            app.talaria.helpers.StepEnd.Reported -> "Helper reported back" to agentSays(s.agent, app.talaria.notify.finishedPreview(app.talaria.history.AnswerCards.plain(words.orEmpty(), answerCards.value)))
            app.talaria.helpers.StepEnd.Unfinished -> "Helper didn't finish" to about(s.agent, "Open the chat to look.")
            app.talaria.helpers.StepEnd.Stopped -> "Helper stopped" to "${nameOf(s.agent)} restarted while it worked. Nobody knows if it finished."
            app.talaria.helpers.StepEnd.NoNews -> "Talaria stopped watching" to agentSays(s.agent, "no news for a day. Open the chat to look.")
        }
        // A new chat gets its name later, and may not be in the list the phone has saved: the agent, which just answered, has the newest.
        val title = (if (end == app.talaria.helpers.StepEnd.NoNews) null else nameNow(s.agent, s.chat)) ?: chatTitle(s.agent, s.chat, "")
        app.talaria.notify.Notifier.notice(context, app.talaria.notify.Notifier.CH_DONE, "$state · $title", text, s.agent, s.chat, tag = app.talaria.notify.Notifier.reportTag(s.id),
            quiet = how == app.talaria.notify.Delivery.Quiet, about = app.talaria.notify.Notifier.reportAbout(s.key),
            plain = if (end == app.talaria.helpers.StepEnd.Unfinished) app.talaria.notify.Notifier.Plain.Failed else app.talaria.notify.Notifier.Plain.Update)
    }

    /** #132: the helpers that finished since the last look, as (task, helper). Nothing is followed while the owner hasn't asked for them. */
    private fun helpersDone(states: List<app.talaria.run.RunUi>): List<Pair<app.talaria.run.RunUi, app.talaria.run.LogItem.Tool>> {
        if (!notifyPrefs.value.helpers) { helpersWorking.clear(); return emptyList() }
        val done = ArrayList<Pair<app.talaria.run.RunUi, app.talaria.run.LogItem.Tool>>()
        for (s in states) for (item in s.log) {
            if (item !is app.talaria.run.LogItem.Tool || !item.helper) continue
            val key = s.localId + "|" + item.id
            when (item.status) {
                // Waiting: an approval came while it worked (the log marks the step under way so): not its end.
                app.talaria.run.StepStatus.Running, app.talaria.run.StepStatus.Waiting -> helpersWorking.add(key)
                // A task that ended closes its steps itself: its own notice says how it ended, not each helper's. So does one the owner is stopping.
                else -> if (helpersWorking.remove(key) && s.outcome == null && !s.stopping) done += s to item
            }
        }
        if (helpersWorking.isNotEmpty()) { val ids = states.mapTo(HashSet()) { it.localId + "|" }; helpersWorking.retainAll { k -> ids.any { k.startsWith(it) } } }
        return done
    }

    /** #132: "A helper finished · {chat}", beside the chat's other notice. Only its title: what the helper said stays in the chat. */
    private fun helperNotices(done: List<Pair<app.talaria.run.RunUi, app.talaria.run.LogItem.Tool>>) {
        for ((s, item) in done) {
            val sid = s.sessionId ?: continue
            val how = deliver(app.talaria.notify.NoticeKind.Helper, s.agentId)
            if (how == app.talaria.notify.Delivery.Skip) continue
            val what = if (item.status == app.talaria.run.StepStatus.Fail) "A helper couldn't finish" else "A helper finished"
            app.talaria.notify.Notifier.notice(context, app.talaria.notify.Notifier.CH_DONE, titled(what, s.agentId, sid, s.userText), agentSays(s.agentId, null), s.agentId, sid,
                tag = app.talaria.notify.Notifier.HELPER, quiet = how == app.talaria.notify.Delivery.Quiet)
        }
    }
}

/**
 * Start the service that keeps tasks followed: as soon as a send begins, also just after the app has left the screen (a send
 * held for undo goes then). Not again after Android refused it or timed it out ([refused]): every word a task streams would ask.
 */
internal fun startsService(states: List<app.talaria.run.RunUi>, keepAlive: Boolean, refused: Boolean): Boolean =
    !refused && !keepAlive && states.any(::pending)

/** Something the service runs for: being sent, at work, or its reply being fetched. */
internal fun pending(s: app.talaria.run.RunUi) = !s.synced && !s.sendFailed && !s.parked && s.phase != app.talaria.run.RunPhase.Unknown

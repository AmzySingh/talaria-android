package app.talaria

import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import android.provider.Settings
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.talaria.api.ApiException
import app.talaria.api.HermesClient
import app.talaria.api.SessionDto
import app.talaria.attach.AttachStore
import app.talaria.attach.Attached
import app.talaria.attach.CameraFiles
import app.talaria.attach.Importer
import app.talaria.attach.SentPictures
import app.talaria.chat.ChatModel
import app.talaria.chat.ChatPicks
import app.talaria.chat.ErrorWords
import app.talaria.chat.Forks
import app.talaria.chat.Messages
import app.talaria.chat.ModelCatalog
import app.talaria.chat.Playbooks
import app.talaria.chat.Removals
import app.talaria.chat.SkillCatalog
import app.talaria.data.AddedMessages
import app.talaria.data.AgentConfig
import app.talaria.data.AppStore
import app.talaria.data.ChatCache
import app.talaria.data.Collected
import app.talaria.data.DeferredRows
import app.talaria.data.Drafts
import app.talaria.data.KeptReplies
import app.talaria.data.KeystoreCipher
import app.talaria.data.News
import app.talaria.data.PinStore
import app.talaria.data.SecretCipher
import app.talaria.data.chatKey
import app.talaria.helpers.HelperWatch
import app.talaria.helpers.OpenHelpers
import app.talaria.history.HelperRows
import app.talaria.home.HomeSurfaces
import app.talaria.home.Shortcuts
import app.talaria.jobs.FailedJobs
import app.talaria.jobs.JobForms
import app.talaria.jobs.JobRuns
import app.talaria.jobs.JobsModel
import app.talaria.notify.ChatNames
import app.talaria.notify.CommandPrints
import app.talaria.notify.Delivery
import app.talaria.notify.HelperJob
import app.talaria.notify.HelperNotices
import app.talaria.notify.NoticeKind
import app.talaria.notify.Notifier
import app.talaria.notify.NotifyPrefs
import app.talaria.notify.RunService
import app.talaria.notify.TaskNotices
import app.talaria.notify.WorkingNotice
import app.talaria.notify.delivery
import app.talaria.notify.startsService
import app.talaria.run.Boot
import app.talaria.run.LogItem
import app.talaria.run.RunRegistry
import app.talaria.run.RunTracker
import app.talaria.run.RunUi
import app.talaria.run.Timing
import app.talaria.ui.ChatActions
import app.talaria.ui.SavedTab
import app.talaria.ui.agents.AgentHealth
import app.talaria.ui.chat.failedReason
import app.talaria.ui.project.ProjectBox
import app.talaria.ui.theme.Look
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Hand-rolled dependency graph: one per process. */
class AppGraph(
    val context: Context,
    cipher: SecretCipher = KeystoreCipher(),
    parentScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    val http: OkHttpClient = HermesClient.defaultHttp(),
    cacheDir: File = File(context.cacheDir, "chats"),
    private val observeProcess: Boolean = true,
    dataStore: DataStore<Preferences>? = null,
    timing: Timing = Timing(),
    bootNow: (() -> Boot)? = null,
    attachDir: File = File(context.noBackupFilesDir, "attached"),
    /** Whether the app starts as on screen. On a phone Android says so a moment later. */
    startsInFront: Boolean = !observeProcess,
) {
    /**
     * The app's own work, which outlives screens. Storage that is full or can't be read (or a network failure no caller
     * caught) only fails that one piece of work; each caller that can say so, says so. It never takes the app down.
     * Anything else is a bug and still crashes, as it would have.
     */
    val scope: CoroutineScope = CoroutineScope(parentScope.coroutineContext + CoroutineExceptionHandler { _, e ->
        if (e !is IOException) Thread.currentThread().let { t -> (t.uncaughtExceptionHandler ?: Thread.getDefaultUncaughtExceptionHandler())?.uncaughtException(t, e) }
    })
    val store = if (dataStore != null) AppStore(dataStore, cipher) else AppStore(context, cipher)
    val pins = PinStore(File(attachDir.parentFile, "pinboards"), cipher, store, scope)
    /** #118: the Pocket inbox (Notes in Saved): notes, photos and shared links kept for later, encrypted, for a week. */
    val collected = Collected(File(attachDir.parentFile, "collected"), cipher, scope)
    val cache = ChatCache(cacheDir)
    /** By project: what is typed over it and not saved yet. */
    internal val projectBoxes = ConcurrentHashMap<String, ProjectBox>()
    /** What is typed over a project goes with it, also when that went because its agent or one of its chats did. */
    internal suspend fun dropProjectBoxes() {
        val had = projectBoxes.keys.toSet(); if (had.isEmpty()) return
        val there = try { store.projectShelf.first() } catch (_: IOException) { return }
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
    val look: StateFlow<Look> = store.settings.map { it.look }
        .let { f -> f.stateIn(scope, SharingStarted.Eagerly, runBlocking { f.first() }) }

    /** Settings → Replies → Answer cards. Read before anything is drawn or sent; a phone that can't read it has none. */
    val answerCards: StateFlow<Boolean> = store.settings.map { it.answerCards }
        .let { f -> f.stateIn(scope, SharingStarted.Eagerly, runBlocking { f.first() }) }

    /** Settings → Replies → Suggest what to type next. As [answerCards]. */
    val suggestNext: StateFlow<Boolean> = store.settings.map { it.suggestNext }
        .let { f -> f.stateIn(scope, SharingStarted.Eagerly, runBlocking { f.first() }) }

    /** #132: which notices the owner wants, read before any is posted. A phone that can't read it posts them as before. */
    val notifyPrefs: StateFlow<NotifyPrefs> = store.notifyPrefs.stateIn(scope, SharingStarted.Eagerly, runBlocking { store.notifyPrefsNow() })

    /** How the chat screens word an agent's errors: the screens' own words ([ChatActions]). */
    val apiErrorWords: ErrorWords = object : ErrorWords {
        override fun text(agent: AgentConfig, e: ApiException) = ChatActions.errorText(agent, e, Tailscale.off(context))
        override fun show(say: Messages, agent: AgentConfig, e: ApiException) = ChatActions.showError(context, say, agent, e)
    }

    private val clients: AgentClients = AgentClients(store, agents, http, allowCleartextLocalhost, onAnswer = { id, c -> health.answered(id, c) })
    /** The client for an agent, rebuilt when its URL changes. */
    fun client(agentId: String): HermesClient? = clients.of(agentId)
    fun forgetKey(agentId: String) = clients.forgetKey(agentId)
    /** What notices call a chat and its agent. */
    val names: ChatNames = ChatNames(agents, cache, ::client)

    /**
     * Forgets an agent: its address and key, and everything the phone keeps for its chats (in one write), its tasks and what
     * was attached for it. Tasks are let go first, so none saves its record again after. False: the
     * phone's storage couldn't be changed, so it is still listed with its drafts, kept replies and attachments (its tasks,
     * let go before that, are followed again at the next start).
     */
    suspend fun removeAgent(id: String): Boolean = try { removing(id); true } catch (_: IOException) { false }

    private suspend fun removing(id: String) {
        fun release() = runs.trackers.value.filter { it.state.value.agentId == id }.forEach { runs.release(it) }
        var theirs = attachedTo(id)
        release()
        theirs = (theirs + attachedTo(id)).distinct()
        release() // sent from another screen meanwhile
        // Forgotten here only once storage has, and nothing of it is written back meanwhile.
        // #118: its playbooks go with it in that write; their home-screen shortcuts are greyed once it has.
        val playbooks = try { store.playbooksNow().filter { it.agentId == id }.map { it.id } } catch (_: IOException) { emptyList() }
        theirs = theirs + drafts.forgetAgent(id) { keptReplies.forgetAgent(id) { deferredRows.forgetAgent(id) { added.forgetAgent(id) { openHelpers.forgetAgent(id) { store.removeAgent(id) } } } } }
        dropProjectBoxes()
        playbooks.forEach { Playbooks.unpin(context, it) }
        Notifier.cancelAgent(context, id)
        withContext(cacheIo) { cache.sessions(id) }?.forEach { Notifier.cancel(context, id, it.id) } // also those an older version posted without saying whose
        importer.free(theirs.distinct())
        helpers.forget("$id/")
        forgetKey(id)
        withContext(cacheIo) { cache.forgetAgent(id) }
        sent.forgetAgent(id) // only now is it gone for one still on its way there
        withTimeoutOrNull(2_000) { agents.first { l -> l.none { it.id == id } } } // only then is it known to be gone
        Shortcuts.agentRemoved(context, id) // after that: a list from before can't bring it back
    }

    private val bootId = runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT).toString() }.getOrElse { UUID.randomUUID().toString() }
    private val jobRuns = JobRuns(store, SystemClock::elapsedRealtime, bootId)
    private val jobsModels = HashMap<String, JobsModel>()
    /** #159: the job being written, whatever screen is in front. In memory only. */
    val jobForms = JobForms()
    /** #110: /branch, with its id kept across screens and restarts. */
    val forks = Forks(store)

    /** One per agent and address for the whole app (main thread). A changed address or key gets a new one. */
    fun jobs(agentId: String): JobsModel? {
        val c = client(agentId) ?: return null
        jobsModels[agentId]?.let { if (it.client === c) return it }
        val url = agents.value.firstOrNull { it.id == agentId }?.baseUrl ?: return null
        return JobsModel(c, { names.agent(agentId) }, scope, jobRuns.at(url), current = { client(agentId) === c })
            .also { jobsModels[agentId] = it }
    }

    val foreground = MutableStateFlow(startsInFront)
    /** How often the app has come back to the screen. Counted from the start, so a screen opened later can't miss one. */
    val returns = MutableStateFlow(0)
    /** The screen was left, or is back: Android says that the app is away only later ([TaskNotices.leaving]). */
    fun leaving(now: Boolean) = notices.leaving(now)
    /** By chat: what its screens share while its name, pin or model is being changed. */
    private val picks = ConcurrentHashMap<String, ChatPicks>()
    fun picksOf(agentId: String, sessionId: String): ChatPicks = picks.getOrPut(chatKey(agentId, sessionId)) { ChatPicks() }
    /** The tasks from before Android closed the app are followed again: before that, one that isn't there may still be running. */
    internal val restored = CompletableDeferred<Unit>()

    /** Android refused the service (or timed it out): not asked again, on every word a task streams, until the app is back in front. */
    @Volatile var serviceRefused = false

    /** Android ended the service, or wouldn't let it start: what it followed goes on without the phone. */
    fun serviceGone() { serviceRefused = true; keepAlive.value = false; scope.launch { onRunStates(runs.states.value) } }

    // What has run out of Collected also goes when the app comes back, not only at its start or on its screen.
    init { scope.launch { returns.collect { if (it > 0) try { collected.load() } catch (_: IOException) { } } } }
    /** #195: the tab Saved opens on: the last one the owner chose, also after the app was closed. Null until read: Notes. */
    private var tabUsed: SavedTab? = null
    init { scope.launch { store.savedTab.first().let { name -> if (tabUsed == null) tabUsed = SavedTab.entries.firstOrNull { it.name == name } } } }
    var savedTab: SavedTab
        get() = tabUsed ?: SavedTab.Notes
        set(tab) { if (tab != tabUsed) { tabUsed = tab; scope.launch { try { store.setSavedTab(tab.name) } catch (_: IOException) { } } } }
    /** Tasks whose agent was asked how busy it is (once per task, whichever screen shows it). */
    val busyLooked: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** A chat's record as an edit left it (agent id, record): every screen showing that chat takes it. */
    val sessionEdits = MutableSharedFlow<Pair<String, SessionDto>>(extraBufferCapacity = 16)
    /** Set while the foreground service keeps a run alive in the background (stage 3). */
    val keepAlive = MutableStateFlow(false)
    private val followAllowed = MutableStateFlow(startsInFront)

    /** Held while a message becomes a task: whether one runs already is looked at under it (SPEC 7.8: never two side by side in a chat). */
    val starting = Mutex()
    /** Runs follow their streams off the main thread; the UI observes their StateFlows. */
    val runScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, _ -> /* never crash the app over one run */ })
    val attached = AttachStore(attachDir, cipher)
    /** The pictures that were sent, for the chats to show. */
    val sent = SentPictures(File(attachDir.parentFile, "sent"), attached, cipher, scope, gone = { a, s -> cache.gone(a, s) }).also { it.open() }
    val keptReplies = KeptReplies(store, scope)
    val deferredRows = DeferredRows(store, scope)
    /** #223: what was added to running tasks. */
    val added = AddedMessages(store, scope)
    /** #222: what is known of the helpers of the chats that were looked at. */
    val helpers = HelperWatch(::client)
    /** #222: those still at work when the app is closed. */
    val openHelpers = OpenHelpers(store, scope, ::client, helpers, away = { !foreground.value },
        isUp = { Notifier.isUp(context, Notifier.reportAbout(it.key)) }, tell = { s, end, words -> helperNotices.ended(s, end, words) })
    init { scope.launch { openHelpers.any.collect { if (it != null) HelperJob.keep(context, it) } } }
    val runs = RunRegistry(
        runScope, store, ::client, followAllowed, timing = timing, agents = { agents.value }, visible = foreground,
        kept = keptReplies, deferred = deferredRows, added = added, locked = { locked }, attached = attached, sent = sent,
        bootNow = bootNow ?: { Boot(bootId, SystemClock.elapsedRealtime()) }, cards = { answerCards.value }, suggests = { suggestNext.value },
    )
    val health = AgentHealth(::client, scope, tailscaleOff = { Tailscale.off(context) }, now = SystemClock::elapsedRealtime)
    /** #203: the network changed, or the app came back to the front. Away, nothing is asked: coming back asks. */
    private fun checkAgents() { if (foreground.value) health.checkAgain({ agents.value.map { it.id } }) { foreground.value } }
    internal var networks: Networks? = null
        private set
    private var reconnecting: Job? = null
    /**
     * The phone's networks changed. Idle connections go at once. [lines]: open streams are taken up again as well, from the last
     * thing they gave, so nothing is lost or sent twice: once for one change, however often it is told (#203).
     */
    private suspend fun networkNews(lines: Boolean) {
        checkAgents()
        if (lines) { reconnecting?.cancel(); reconnecting = scope.launch { delay(500); evictIdle(); runs.reconnectAll() } }
        evictIdle()
    }
    val models = ModelCatalog(clients = ::client)
    /** #193: the unread chats and how their tasks ended, read as the app starts. */
    val news: StateFlow<News> = store.news.stateIn(scope, SharingStarted.Eagerly, News())
    init {
        runs.whyFailed = { s -> failedReason(s, names.agent(s.agentId)) }
        runs.turnIn = { a, s -> picksOf(a, s).firstTurn() }
        runs.isDeleted = { a, s -> cache.gone(a, s) }
        runs.providerOf = { a, m -> ModelCatalog.providerFor(models.options.value[a], m) }
        runs.loadModels = { a -> if (models.options.value[a] == null) models.load(a) }
        runs.sendable = { a, c -> ModelCatalog.sendable(models.options.value[a], c) }
    }
    val skills = SkillCatalog(::client)

    /** The time since the phone started, which nobody can set (tests set their own). */
    internal var elapsed: () -> Long = { SystemClock.elapsedRealtime() }
    /** #132: when the app last left the screen ([elapsed]); null until it has been on screen and left. */
    @Volatile private var leftAtMs: Long? = null
    /** #222: Android started the app only to look at helpers: nobody followed its tasks, so nothing new is known of them, and nothing is said of them at each such time. */
    @Volatile private var onlyChecking = false
    internal fun wokenToCheck() { onlyChecking = leftAtMs == null && !foreground.value && !keepAlive.value }
    /** #132: how a notice of [kind] from [agentId] is to be given now. */
    private fun deliver(kind: NoticeKind, agentId: String): Delivery = delivery(kind, agentId, notifyPrefs.value, leftAtMs?.let { elapsed() - it })

    private val workingNotice: WorkingNotice = WorkingNotice(runs, agents, names)
    /** What the working notice shows now. */
    fun working(): Notifier.Working = workingNotice.now()
    private val helperNotices: HelperNotices = HelperNotices(context, runs, store, names, notifyPrefs, answerCards, ::deliver)
    val prints = CommandPrints(File(attachDir.parentFile, "print-key"))
    val notices: TaskNotices = TaskNotices(
        context, runs, agents, names, foreground, answerCards, prints,
        elapsed = { elapsed() }, deliver = ::deliver,
        serviceGone = { serviceRefused && !keepAlive.value }, onlyChecking = { onlyChecking },
        limitOf = { s -> ModelCatalog.limitOf(s, models.options.value[s.agentId]) },
    )

    /** Whether a scheduled job's last run failed, looked at only while the app is in front and unlocked. */
    val failedJobs = FailedJobs(store, agents, ::client, { foreground.value && !locked.value }, { elapsed() }, bootId)

    val drafts = Drafts(store, scope, agentExists = { id -> agents.value.any { it.id == id } })
    /** WRITE-9: words that were removed, and their Undo. */
    val removals = Removals(drafts, scope, shown = { box -> looking.any { (screen, key) -> key == box && (screen as? ChatModel)?.wordsBack() == true } })

    val importer = Importer(context, scope, attached, drafts).also { it.onAttached = ::noteAttached }

    /** Once for each agent, with its own name. */
    private fun noteAttached(agentId: String) {
        val a = agents.value.firstOrNull { it.id == agentId } ?: return
        scope.launch {
            var first = false
            try { store.updateSettings { s -> first = agentId !in s.attachNoted; s.copy(attachNoted = s.attachNoted + agentId) } } catch (_: IOException) { } // a full phone: said again next time
            if (first) importer.say("${a.name} may remember what you attach.")
        }
    }

    /** What is attached to the unsent messages of a chat or an agent that is going. Ask before they are forgotten, [Importer.free] it after. */
    fun attachedTo(agentId: String, sessionId: String? = null): List<Attached> {
        val key = sessionId?.let { chatKey(agentId, it) }
        return (if (key != null) drafts.files(key) else drafts.filesOfAgent(agentId)) +
            runs.trackers.value.map { it.state.value }.filter { it.agentId == agentId && (sessionId == null || it.sessionId == sessionId) }.flatMap { it.files }
    }

    val unread: UnreadChats = UnreadChats(context, store, scope, runs, inView = { foreground.value && !locked.value && !goingElsewhere() })
    /** See [UnreadChats.looking]. */
    val looking: ConcurrentHashMap<Any, String> get() = unread.looking
    fun seen(agentId: String, sessionId: String, count: Int?) = unread.seen(agentId, sessionId, count)
    fun lookedAt(agentId: String, sessionId: String) = unread.lookedAt(agentId, sessionId)

    /** A chat to open (from a notification tap): (agentId, sessionId). The UI consumes and clears it. */
    val openRequest = MutableStateFlow<OpenRequest?>(null)
    /** The working notice for several tasks was tapped: the sheet of all of them, once unlocked. The UI consumes and clears it. */
    val tasksRequest = MutableStateFlow<Any?>(null)
    /** The sheet of all tasks is over what is on screen: the chat under it isn't being looked at. */
    val tasksOpen = MutableStateFlow(false)
    /** #118: a playbook's launcher shortcut was tapped (its id): its form on a new chat, once unlocked. The UI consumes and clears it. */
    val playbookRequest = MutableStateFlow<String?>(null)
    /** #159: "New chat with …" on the app's icon was tapped: that new chat, once unlocked. The UI consumes and clears it. */
    val newChatRequest = MutableStateFlow<Shortcuts.NewChat?>(null)
    /** Text another app shared. It waits here until the owner has unlocked the app and chosen an agent, or dismissed it. */
    val shared = MutableStateFlow<SharedText?>(null)
    /** #118: the Capture tile was tapped: Collected, ready to type, once unlocked. The UI consumes and clears it. */
    val captureRequest = MutableStateFlow<Any?>(null)
    /** The widget or the tasks tile was tapped: what it announces, once unlocked. The UI consumes and clears it. */
    val homeRequest = MutableStateFlow<HomeSurfaces.Tap?>(null)
    /** One tap on a notification. Two taps on the same chat are never equal, so the second isn't taken for the first. */
    class OpenRequest(val agentId: String, val sessionId: String)

    /** A tap on a notice, a tile or a shortcut, or a share, is about to show something else than the chat left open, or the tasks sheet is over it. */
    fun goingElsewhere(): Boolean = tasksOpen.value ||
        listOf(openRequest, tasksRequest, playbookRequest, newChatRequest, shared, captureRequest, homeRequest).any { it.value != null }
    val elsewhere: Flow<Boolean> =
        combine(listOf(openRequest, tasksRequest, tasksOpen, playbookRequest, newChatRequest, shared, captureRequest, homeRequest)) { goingElsewhere() }

    /** App lock (§9): [locked] is true while the app's content must be hidden. */
    val lock = AppLock(store.settings, scope, active = observeProcess)
    val locked: MutableStateFlow<Boolean> get() = lock.locked
    /** The phone can't authenticate (no screen lock set): the lock screen explains how to fix it. */
    val lockProblem = MutableStateFlow(false)

    /** #118: the home-screen widget and the Quick Settings tile, from the tasks the app follows and its unread chats. */
    val home = HomeSurfaces(context, scope,
        // A task nobody follows is one to check, whether it was given up or Android ended the service: as "Lost touch with …".
        combine(runs.quietStates, notices.alone) { l, gone -> if (gone) l.map { if (it.runId != null) it.copy(parked = true) else it } else l },
        store.unread, agents, store.settings, draw = observeProcess)

    /** Counts up when what notices may show has changed: the service posts its own again. */
    val noticesChanged = MutableStateFlow(0)

    init {
        // Warm decrypted keys off the main thread so requests never block on DataStore.
        scope.launch(Dispatchers.IO) { clients.warmKeys() }
        val started = System.currentTimeMillis()
        scope.launch {
            withContext(cacheIo) { agents.value.forEach { cache.sessions(it.id) } } // the chats' titles, for restored tasks' notices too
            runs.restore()
            restored.complete(Unit)
            notices.takeOverFromBefore()
        }
        sweep(started)
        lock.onTurnedOn = { Notifier.cancelAll(context); notices.forgetAsks(); noticesChanged.value += 1 } // what still waits is said again, without the titles
        runs.onUndelivered = ::settleAddition
        if (observeProcess) {
            Notifier.channels(context)
            runs.onSettled = { t -> onRunSettled(t) }
            scope.launch { runs.states.collect { onRunStates(it) } }
            scope.launch(Dispatchers.Default) { Shortcuts.follow(context, agents, store.agentUses, store.settings.map { it.appLock }, foreground) }
        }
        followForeground()
        scope.launch { keepAlive.collect { updateFollow() } }
        if (observeProcess) {
            ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) { foreground.value = true }
                override fun onStop(owner: LifecycleOwner) { foreground.value = false }
            })
            val cm = context.getSystemService(ConnectivityManager::class.java)
            networks = cm?.let { Networks(it) { lines -> scope.launch { networkNews(lines) } } }
            scope.coroutineContext[Job]?.invokeOnCompletion { networks?.stop() }
        }
    }

    /** Clears away what a kill or an older version left behind, but nothing newer than this start ([started]). */
    private fun sweep(started: Long) {
        scope.launch(Dispatchers.IO) {
            // Left over from a kill: what no draft and no message refers to, both seen at one moment.
            runCatching { attached.sweep(store.attachedIds(), started - 2_000) }
            runCatching { sent.onlyOf(store::agentIdsOrNull) } // killed while one was removed
            runCatching { sent.sweep(store.attachedIds(), started - 2_000) }
            runCatching { context.noBackupFilesDir.listFiles()?.filter { it.name.startsWith("pdf") && it.name.endsWith(".tmp") && it.lastModified() < started - 60_000 }?.forEach { it.delete() } }
            runCatching { CameraFiles.sweep(context.cacheDir, started) } // never a photo the camera hasn't answered yet
        }
        scope.launch(Dispatchers.IO) { runCatching { cache.cleanOldCopies() } }
        // The lock-screen push is gone: what an older version saved for it goes too.
        scope.launch(Dispatchers.IO) {
            runCatching { store.forgetPush() }
            // and what the push library kept itself, as far as it is the app's own files
            runCatching { File(context.dataDir, "shared_prefs").listFiles()?.filter { "unifiedpush" in it.name.lowercase() }?.forEach { context.deleteSharedPreferences(it.nameWithoutExtension) } }
        }
    }

    /** What the app does as it leaves the screen and comes back. */
    private fun followForeground() {
        scope.launch {
            var away = false
            var shown = false
            foreground.collect {
                if (!it && shown) leftAtMs = elapsed()
                updateFollow()
                if (observeProcess) { if (it) serviceRefused = false; onRunStates(runs.states.value) }
                if (!it) {
                    away = shown
                    notices.endedWhileLeaving().forEach { t -> runs.endedUnseen(t); onRunSettled(t) }
                    return@collect
                }
                shown = true
                // After real time away the connections may be silently dead: gone before anything asks over them, then the streams are taken up again.
                if (observeProcess) { if (away && leftAtMs?.let { t -> elapsed() - t > 20_000 } == true) { evictIdle(); runs.reconnectAll() } else runs.kickAll() }
                if (away) { away = false; returns.value += 1; checkAgents() }
            }
        }
    }

    /** After sleep or a network change pooled sockets are dead: drop them so the next call starts fresh. Never on the main thread: closing one there fails, and the rest stay. */
    private suspend fun evictIdle() = withContext(Dispatchers.IO) { runCatching { http.connectionPool.evictAll() }; Unit }

    private fun updateFollow() { if (foreground.value || keepAlive.value) onlyChecking = false; followAllowed.value = foreground.value || keepAlive.value }

    /** Starts the foreground service for live runs, and lets the notices look at them. */
    private fun onRunStates(states: List<RunUi>) {
        if (startsService(states, keepAlive = keepAlive.value, refused = serviceRefused) && !RunService.start(context)) serviceRefused = true
        val helpersDone = helperNotices.finished(states) // also while in front: a helper seen working then can finish once the app is away
        notices.onStates(states)
        if (!foreground.value) helperNotices.sayFinished(helpersDone)
    }

    /**
     * [s]'s end says which words didn't reach it. If they are the one addition to it that only "may have been added", now it's certain.
     * Only that end tells: what is saved for the chat waits there from any task. An end that wasn't seen through (the app was closed) leaves the notice.
     * Looked at when it ends, and when an answer that was still awaited then turns out lost: whichever is later finds both.
     */
    fun settleAddition(s: RunUi) {
        if (!s.synced) return // its end is still to come
        val back = s.pendingSteer?.trim() ?: return; val key = chatKey(s.agentId, s.sessionId ?: return)
        scope.launch {
            drafts.loaded()
            drafts.maybeAdded(key).filter { it.task == s.localId && it.words.trim() == back }.singleOrNull()?.let { drafts.dropAddition(key, it.id) }
        }
    }

    /** A task ended: the helpers it sent off may outlive it, and its end is said if you're elsewhere. */
    private fun onRunSettled(t: RunTracker) {
        val s = t.state.value
        val sid = s.sessionId ?: return
        // #222: its newest rows may not go back to the step that sent helpers (long ago, or summarised away meanwhile), or couldn't be read.
        val rows = s.transcript.orEmpty()
        val ended = HelperRows.ended(rows)
        val sentOff = HelperRows.sent(rows)
        val since = s.startedAtMs / 1000.0 - 30
        val all = s.log.count { it is LogItem.Tool && HelperRows.sendsOff(it) }
        openHelpers.ended(s.agentId, sid, sentOff.filterNot { it.over(ended) }, since.takeIf { all > sentOff.count { (it.sentAt ?: 0.0) >= since } }, all)
        notices.ended(t)
    }

    /** #222: one look at the open helpers with the app closed, once it knows its chats' titles and whether notices may show them. */
    internal suspend fun checkHelpers() { restored.await(); lock.known.first { it }; openHelpers.check() }
}

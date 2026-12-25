package app.talaria.ui.agents

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.AppGraph
import app.talaria.Tailscale
import app.talaria.api.APPROVAL_TIMEOUT_MINUTES
import app.talaria.api.ApiException
import app.talaria.api.DEFAULT_APPROVAL_TIMEOUT_MINUTES
import app.talaria.api.HermesClient
import app.talaria.data.AgentConfig
import app.talaria.data.KeyRefused
import app.talaria.ui.common.CentredPage
import app.talaria.ui.common.ConfirmDialog
import app.talaria.ui.common.Field
import app.talaria.ui.common.GoldButton
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.SectionLabel
import app.talaria.ui.common.Signature
import app.talaria.ui.common.Signatures
import app.talaria.ui.common.Spinner
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.common.SwitchRow
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

@Composable
private fun TopBar(title: String, onBack: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconTap(onClick = onBack, label = "Back") { StrokeIcon(Ico.back, T.text, 22.dp) } else Spacer(Modifier.size(12.dp))
        Text(title, color = T.text, fontFamily = Inter, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp).semantics { heading() })
    }
}

/** §5.6: the list of agents, with status and Add. */
@Composable
fun AgentsScreen(graph: AppGraph, onBack: () -> Unit, onEdit: (String?) -> Unit, onJobs: (String) -> Unit = {}) {
    val agents by graph.agents.collectAsState()
    val health by graph.health.status.collectAsState()
    val marks = remember(agents) { Signatures.of(agents) }
    LaunchedEffect(agents.map { it.id to it.baseUrl }) { graph.health.refresh(agents.map { it.id }) }
    ShowsReach(graph, agents.map { it.id }) // #203
    Column(Modifier.fillMaxSize().background(T.bg).statusBarsPadding().navigationBarsPadding()) {
        TopBar("Agents", onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            agents.forEach { a ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(T.row).background(T.surface).border(1.dp, T.lineSoft, T.row)
                        .clickable(role = Role.Button) { onEdit(a.id) }.padding(horizontal = 14.dp, vertical = 10.dp).testTag("agentRow-${a.id}"),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Signature(marks[a.id], dotColor(a, health[a.id]), 13.dp)
                    Column(Modifier.weight(1f)) {
                        Text(a.name, color = T.text, fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        val st = health[a.id]
                        Text(
                            listOfNotNull(a.baseUrl.removePrefix("https://"), reachLine(a, st).short, st?.version?.let { "Hermes $it" }).joinToString(" · "),
                            color = T.text3, fontFamily = Inter, fontSize = 13.sp, maxLines = 2,
                        )
                    }
                    Text("Edit", color = T.text2, fontFamily = Inter, fontSize = 14.sp)
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.row).background(T.surface).border(1.dp, T.lineSoft, T.row)
                        .clickable(role = Role.Button) { onJobs(a.id) }.padding(horizontal = 14.dp).testTag("jobs-${a.id}"),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    StrokeIcon(Ico.clock, T.text3, 16.dp)
                    Text("Scheduled jobs on ${a.name}", color = T.text2, fontFamily = Inter, fontSize = 14.sp, modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(4.dp))
            }
            Spacer(Modifier.height(4.dp))
            PillButton("Add an agent", { onEdit(null) }, modifier = Modifier.fillMaxWidth().testTag("addAgent"), height = 48.dp, shape = T.row)
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** Plain-word result of "Test connection" (§5.6). */
sealed interface TestResult {
    data object Running : TestResult
    /** [form]: what was typed can't be used at all, so nothing was asked. [tailscaleOff]: the phone knows why; the way to turn it on is shown. */
    data class Done(val ok: Boolean, val text: String, val form: Boolean = false, val tailscaleOff: Boolean = false) : TestResult
}

private val TWO_SCHEMES = Regex("^(https?://\\s*)+(?=https?://)", RegexOption.IGNORE_CASE)

/**
 * An address as it was pasted: into a box that already says "https://", or without it, or with the end of a browser's
 * address after `?` or `#`. Whether it is a usable one is [HermesClient.parseBaseUrl]'s to say.
 */
internal fun tidyAddress(raw: String): String {
    var s = raw.trim().replace(TWO_SCHEMES, "")
    if (s.length > "https://".length) s = s.removeSuffix("https://") // pasted in front of it
    s = s.substringBefore('#').substringBefore('?')
    return if (s.isEmpty() || "://" in s) s else "https://$s"
}

/** A key as it was pasted: the whole line of the agent's settings, a header, or in quotes. */
internal fun tidyKey(raw: String): String {
    fun bare(s: String) = s.trim().let { t -> if (t.length > 1 && t.first() == t.last() && t.first() in "\"'") t.substring(1, t.length - 1).trim() else t }
    return bare(bare(raw).removePrefix("API_SERVER_KEY=").removePrefix("Bearer "))
}

/** Why `/health` didn't answer as Hermes does: nothing there, something else there, or Hermes itself not running. */
private fun healthWords(e: Exception, tailscaleOff: Boolean): TestResult.Done {
    fun no(text: String) = TestResult.Done(false, text)
    val causes = generateSequence(e as Throwable) { it.cause }.take(8).toList()
    val notRunning = no("The machine answers, but Hermes isn't running there. Start it, or check the port.")
    val notHermes = no("Something answers there, but it isn't Hermes. Check the address and the port.")
    return when ((e as? ApiException)?.kind) {
        null, ApiException.Kind.Network -> when {
            causes.any { it is javax.net.ssl.SSLException } -> no("Something answers there, but the secure connection failed. Check the address, the port and the machine's certificate.")
            causes.any { it is java.net.ConnectException } && causes.any { "refused" in it.message.orEmpty() } -> notRunning
            tailscaleOff -> TestResult.Done(false, "Tailscale is off, so this address can't be reached.", tailscaleOff = true)
            causes.any { it is java.net.UnknownHostException } -> no("Can't find this address. Check how it's written, and check Tailscale is on.")
            else -> no("Can't reach this address. Check it, and check Tailscale is on.")
        }
        ApiException.Kind.Unavailable -> notRunning
        ApiException.Kind.Server -> if (e.status == 0 || e.status in 300..399) notHermes else no("Something answers there, but with an error. Try again in a moment.")
        ApiException.Kind.RateLimited -> no("The machine is busy. Try again in a moment.")
        else -> notHermes
    }
}

suspend fun testConnection(graph: AppGraph, url: String, key: String?, existingId: String?): TestResult.Done {
    fun unusable(text: String) = TestResult.Done(false, text, form = true)
    val address = tidyAddress(url)
    val base = HermesClient.parseBaseUrl(address, graph.allowCleartextLocalhost)
        ?: return unusable(if (address.startsWith("http://", ignoreCase = true)) "Use an https:// address. Plain http is not allowed." else "That address doesn't look right. It should start with https://")
    // A saved key is only ever sent to the address it was saved with: a new address needs the key typed again.
    val savedKey = existingId?.let { graph.store.apiKeyFor(it, base.toString().trimEnd('/')) }
    val typed = tidyKey(key.orEmpty())
    if (typed.isNotEmpty() && !HermesClient.keyLooksValid(typed)) return unusable("The key has a hidden or unusual character in it. Copy it again and paste it here.")
    val effectiveKey = typed.ifEmpty { savedKey }
    if (effectiveKey.isNullOrBlank()) {
        val kept = existingId != null && graph.store.hasKey(existingId)
        val moved = graph.agents.value.firstOrNull { it.id == existingId }?.baseUrl != base.toString().trimEnd('/')
        return unusable(if (!kept) "Add the agent's API key first." else if (moved) "The address changed. Type the API key again so it's only sent to the new address."
            else "The phone couldn't read the saved key. Try again, or type the key again.")
    }
    val client = HermesClient(base, { effectiveKey }, graph.http)
    val health = try { client.health() } catch (e: CancellationException) { throw e } catch (e: Exception) { return healthWords(e, Tailscale.off(graph.context)) }
    return try {
        val caps = client.capabilities()
        val mode = if (caps.authorityMode) "" else " It runs an older mode: questions from the agent won't appear."
        TestResult.Done(true, "Connected. Hermes ${health.version ?: ""} is online and the key works.".replace("  ", " ") + mode)
    } catch (e: CancellationException) { throw e
    } catch (e: Exception) {
        if ((e as? ApiException)?.kind == ApiException.Kind.Unauthorized) TestResult.Done(false, "The agent is online, but it rejected the key.")
        else TestResult.Done(false, "The agent is online but didn't answer properly. Try again in a moment.")
    }
}

/**
 * What is typed in an agent's form, kept by its screen ([app.talaria.ui.Screen.AgentEdit.form]) and there as it is typed, not when it is
 * drawn next: a tap on the widget can come in between. Never in saved instance state: the key.
 */
internal class AgentForm(existing: AgentConfig?, agents: List<AgentConfig>) {
    // A new agent's isn't asked: the first that no other has, and the next in turn once all are taken.
    private val savedColor = existing?.color ?: T.agentPalette.firstOrNull { c -> agents.none { it.color == c } } ?: T.agentPalette[agents.size % T.agentPalette.size]
    private val savedMinutes = (existing?.approvalTimeoutMinutes?.takeIf { it in APPROVAL_TIMEOUT_MINUTES } ?: DEFAULT_APPROVAL_TIMEOUT_MINUTES).toString()
    private val savedName = existing?.name.orEmpty()
    private val savedUrl = existing?.baseUrl ?: "https://"
    private val savedUndo = existing?.undoSend ?: false
    var name by mutableStateOf(savedName)
    var url by mutableStateOf(savedUrl)
    var key by mutableStateOf("")
    var color by mutableStateOf(savedColor)
    var undoSend by mutableStateOf(savedUndo) // #57
    var approvalMinutes by mutableStateOf(savedMinutes)
    /** Being saved as it is: what is typed now would be lost when the form closes, so nothing more is taken. */
    var writing by mutableStateOf(false)
    var removing by mutableStateOf(false)
    /** Something was opened over the form while its Save still checked the agent: nothing was saved, and the form says so when it is back. */
    var cutOff by mutableStateOf(false)
    /** Something is typed that would be lost. Not while it is being saved or removed: gone back to, it would add the agent twice. */
    val halfTyped: Boolean get() = !writing && !removing && (name != savedName || url != savedUrl || key.isNotEmpty() || color != savedColor || undoSend != savedUndo || approvalMinutes != savedMinutes)
}

/** Add or edit one agent. The key is write-only: it is never shown again (§5.6, §9). [held]: its screen, which keeps what is typed. */
@Composable
internal fun AgentEditScreen(graph: AppGraph, agentId: String?, firstRun: Boolean, onDone: () -> Unit, onBack: (() -> Unit)?, held: app.talaria.ui.Screen.AgentEdit? = null) {
    val existing = remember(agentId) { graph.agents.value.firstOrNull { it.id == agentId } }
    val form = remember(agentId) { held?.form ?: AgentForm(existing, graph.agents.value).also { held?.form = it } }
    var name by form::name
    var url by form::url
    var key by form::key
    var color by form::color
    var undoSend by form::undoSend
    var approvalMinutes by form::approvalMinutes
    var writing by form::writing
    var removing by form::removing
    var test by remember { mutableStateOf<TestResult?>(null) }
    var confirmRemove by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var hasKey by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val agents by graph.agents.collectAsState()
    /** The test on its way, also Save's own: a changed address or key stops it, so no result is shown (or saved) for what is no longer typed. */
    var checking by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(form.cutOff) { if (form.cutOff) { form.cutOff = false; toaster.show("Couldn't save it. Try again.") } }
    fun edit(change: () -> Unit) { if (!writing) change() }
    fun changed() { checking?.cancel(); checking = null; test = null }
    LaunchedEffect(agentId) { hasKey = agentId != null && runCatching { graph.store.hasKey(agentId) }.getOrDefault(false) }

    val approvalTimeout = approvalMinutes.toIntOrNull()?.takeIf { it in APPROVAL_TIMEOUT_MINUTES }
    val address = tidyAddress(url)
    val canSave = name.isNotBlank() && address.length > 8 && (key.isNotBlank() || hasKey) && approvalTimeout != null

    // A new name or colour alone needs no test.
    val connects = existing == null || tidyKey(key).isNotEmpty() || address.trimEnd('/') != existing.baseUrl
    // Tested as typed, and it didn't work: only a second, deliberate tap saves it.
    val failed = connects && (test as? TestResult.Done)?.let { !it.ok && !it.form } == true

    Column(Modifier.fillMaxSize().background(T.bg).statusBarsPadding().navigationBarsPadding().imePadding()) {
        TopBar(if (firstRun) "Add your first agent" else if (existing == null) "Add an agent" else "Edit ${existing.name}", onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (firstRun) {
                Text(
                    "Talaria talks to your own Hermes agents. Add one with its address and API key. Both stay on this phone; the key is encrypted.",
                    color = T.text2, fontFamily = Inter, fontSize = 15.sp, lineHeight = 22.sp,
                )
            }
            Field("Address", url, { edit { url = it.trim(); changed() } }, placeholder = "https://machine.tailnet.ts.net:8443", keyboard = KeyboardType.Uri,
                hint = "The agent's Tailscale address, with https://", modifier = Modifier.testTag("fieldUrl"))
            agents.firstOrNull { it.id != existing?.id && it.baseUrl == address.trimEnd('/') }?.let {
                Text("${it.name} already uses this address.", color = T.gold, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite })
            }
            Field(
                "API key", key, { edit { key = it; changed() } }, secret = true,
                placeholder = if (hasKey) "Saved. Type a new key to replace it." else "API_SERVER_KEY from the agent",
                hint = "It can't be shown again once saved.", modifier = Modifier.testTag("fieldKey"),
            )
            WhereToFind()
            Field("Name", name, { edit { name = it } }, placeholder = "What you call this agent", modifier = Modifier.testTag("fieldName"))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton("Test connection", {
                    test = TestResult.Running
                    checking = scope.launch { test = testConnection(graph, url, key, agentId) }
                }, enabled = test != TestResult.Running && !saving && address.length > 8, modifier = Modifier.testTag("testConnection"))
                if (test == TestResult.Running) Spinner(T.text3, 16.dp)
            }
            (test as? TestResult.Done)?.let { r ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("testResult").semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                    StrokeIcon(if (r.ok) Ico.check else Ico.alert, if (r.ok) T.ok else T.fail, 18.dp)
                    Text(r.text, color = T.text, fontFamily = Inter, fontSize = 14.5.sp, lineHeight = 21.sp)
                }
                if (r.tailscaleOff) PillButton(Tailscale.OPEN, { Tailscale.openOr(ctx, toaster) }, height = 48.dp, modifier = Modifier.testTag("openTailscale"))
            }
            // Picked for a new agent: a colour no other agent has, and no wait. Changed here, once it is known to work.
            if (existing != null) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionLabel("Colour", Modifier.padding(horizontal = 4.dp))
                    T.agentPalette.zip(COLOUR_NAMES).chunked(4).forEach { rowColours ->
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            rowColours.forEach { (c, name) ->
                                val sel = c == color
                                Box(
                                    Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.RadioButton) { edit { color = c } }
                                        .border(2.dp, if (sel) T.text else Color.Transparent, CircleShape)
                                        .padding(6.dp).background(T.agent(c), CircleShape)
                                        .semantics { selected = sel; contentDescription = name },
                                )
                            }
                        }
                    }
                }
                // #57: a few seconds to take a message back before it leaves the phone
                SwitchRow("Undo send", "Wait 5 seconds before a message goes, with Undo.", undoSend, "undoSendSwitch") { edit { undoSend = it } }
                Field("Approval time estimate (minutes)", approvalMinutes, { edit { approvalMinutes = it.filter(Char::isDigit).take(2) } },
                    keyboard = KeyboardType.Number,
                    hint = "1 to 60 minutes. Used when this agent doesn't send a time limit.",
                    modifier = Modifier.testTag("approvalTimeEstimate"))
                Text("Remove this agent", color = T.fail, fontFamily = Inter, fontSize = 15.sp,
                    modifier = Modifier.clip(T.small).clickable(role = Role.Button) { confirmRemove = true }.padding(vertical = 12.dp, horizontal = 4.dp))
            }
            Spacer(Modifier.height(8.dp))
        }
        Box(Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 20.dp)) {
            GoldButton(if (saving && test == TestResult.Running) "Checking…" else if (failed) "Save anyway" else if (firstRun) "Save and continue" else "Save", onClick = {
                val timeout = approvalTimeout ?: return@GoldButton
                if (saving) return@GoldButton // a second tap would add it twice
                saving = true
                val untested = connects && !failed && (test as? TestResult.Done)?.ok != true
                if (untested) { checking?.cancel(); test = TestResult.Running }
                checking = scope.launch { try {
                    // SCR-5: what the test says comes first; if it isn't well, it is said here and nothing is saved yet.
                    if (untested) { val r = testConnection(graph, url, key, agentId); test = r; if (!r.ok) return@launch }
                    writing = true
                    val baseUrl = (HermesClient.parseBaseUrl(address, graph.allowCleartextLocalhost) ?: return@launch).toString().trimEnd('/')
                    val id = existing?.id ?: UUID.randomUUID().toString()
                    val agent = (existing ?: AgentConfig(id, name.trim(), baseUrl, color))
                        .copy(name = name.trim(), baseUrl = baseUrl, color = color, undoSend = undoSend, approvalTimeoutMinutes = timeout)
                    graph.store.upsertAgent(agent, tidyKey(key).takeIf { it.isNotEmpty() })
                    graph.forgetKey(id)
                    key = ""
                    if (runCatching { graph.store.agentsNow().size <= 1 }.getOrDefault(false)) runCatching { graph.store.setLastAgent(id, used = false) } // saved already: this only picks it for next time
                    withTimeoutOrNull(2_000) { graph.agents.first { l -> l.any { it.id == id && it.baseUrl == baseUrl } } } // the next screen goes by the list
                    graph.scope.launch { graph.health.refresh(listOf(id)) } // not waited for: an agent that is off would hold the form for half a minute
                    toaster.show("Saved")
                    onDone()
                } catch (e: java.io.IOException) { toaster.show(if (e is KeyRefused) "Couldn't save it. Try again." else "Couldn't save it: the phone's storage is full.") } finally { if (writing && !scope.isActive) held?.form = null /* it may be written: gone back to, one more Save would add it twice */; if (!writing && !removing && !scope.isActive) form.cutOff = true; writing = false; if (!removing) saving = false } }
            }, enabled = canSave && !saving, modifier = Modifier.testTag("saveAgent"))
        }
    }
    if (confirmRemove && existing != null) {
        ConfirmDialog(
            "Remove ${existing.name}?",
            "Talaria forgets its address and key, and deletes its saved answers, saved questions, unsent messages and projects from this phone. Chats stay on the agent. To change the key or address, use Save instead.",
            "Remove",
            onConfirm = {
                confirmRemove = false
                changed() // a Save still checking (or writing) ends here: it mustn't add the agent again after
                removing = true
                saving = true // not saved again while it is being removed
                graph.scope.launch { // leaving the screen can't cut it off halfway
                    if (graph.removeAgent(existing.id)) { if (scope.isActive) onDone() }
                    else { removing = false; saving = false; toaster.show("Couldn't remove it: the phone's storage is full.") }
                }
            },
            onDismiss = { confirmRemove = false }, destructive = true,
        )
    }
}

/** Under the two boxes a new owner has to look for: the README's own answer. */
@Composable
private fun WhereToFind() {
    var open by remember { mutableStateOf(false) }
    Column {
        Text("Where do I find these?", color = T.gold, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.heightIn(min = 48.dp).clip(T.small).clickable(role = Role.Button) { open = !open }
                .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }.wrapContentHeight().padding(horizontal = 4.dp).testTag("whereToFind"))
        if (open) Column(Modifier.padding(horizontal = 4.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }.testTag("whereToFindWords"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (words in listOf(
                "Address: one that starts with https:// and that your phone can reach, for example https://agent.example.ts.net:8443. Tailscale with “tailscale serve” is the easy way.",
                "API key: API_SERVER_KEY in the agent's environment, often in ~/.hermes/.env.",
            )) Text(words, color = T.text2, fontFamily = Inter, fontSize = 14.sp, lineHeight = 20.sp)
        }
    }
}

@Composable
fun FirstRunScreen(onStart: () -> Unit) = CentredPage {
    app.talaria.ui.chat.Wings(56.dp, quiet = true)
    Text("Talaria", style = TextStyle(fontFamily = Inter, fontSize = 32.sp, fontWeight = FontWeight.SemiBold, color = T.text, letterSpacing = (-0.6).sp))
    Text("Chat with your own Hermes agents. Chats live on your agents. This phone keeps recent ones so they open fast.", color = T.text2, fontFamily = Inter, fontSize = 16.sp, lineHeight = 24.sp)
    Spacer(Modifier.height(8.dp))
    GoldButton("Add your first agent", onStart, Modifier.testTag("firstRunStart"))
}

private val COLOUR_NAMES = listOf("Teal", "Periwinkle", "Pink", "Orange", "Green", "Blue", "Yellow", "Lavender")

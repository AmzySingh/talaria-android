package app.talaria.ui.settings

import androidx.compose.foundation.selection.selectableGroup
import androidx.biometric.BiometricManager
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.AppGraph
import app.talaria.BuildConfig
import app.talaria.ui.common.CentredPage
import app.talaria.ui.common.GoldButton
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.SectionLabel
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.common.SwitchRow
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(graph: AppGraph, onBack: () -> Unit, onColours: () -> Unit = {}, onGetMore: () -> Unit = {}, onConfirm: (then: () -> Unit) -> Unit = {}) {
    val toaster = LocalToaster.current
    val ctx = LocalContext.current
    // The app's scope: leaving the screen at once must not lose the choice.
    val scope = graph.scope
    val settings by graph.store.settings.collectAsState(initial = app.talaria.data.AppSettings())
    val authenticators = BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
    suspend fun saved(change: (app.talaria.data.AppSettings) -> app.talaria.data.AppSettings) {
        try { graph.store.updateSettings(change) } catch (_: java.io.IOException) { toaster.show("Couldn't save that.") }
    }

    Column(Modifier.fillMaxSize().background(T.bg).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTap(onClick = onBack, label = "Back") { StrokeIcon(Ico.back, T.text, 22.dp) }
            Text("App settings", color = T.text, fontFamily = Inter, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp).semantics { heading() })
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SectionLabel("Colours", Modifier.padding(horizontal = 4.dp))
            ColoursRow(graph.look.collectAsState().value, onColours)
            SectionLabel("Replies", Modifier.padding(horizontal = 4.dp))
            SwitchRow("Answer cards", "Agents may end a reply with a small card of facts and buttons. A tap on a button sends its words as your message. Still new: some models may not get it right.",
                settings.answerCards, "answerCardsSwitch") { on -> scope.launch { saved { it.copy(answerCards = on) } } }
            SwitchRow("Suggest what to type next", "After a reply, the empty message box shows a short suggestion from the agent in faint words. Space puts it in the box. Nothing is sent until you tap Send. Still new: some models may not get it right.",
                settings.suggestNext, "suggestNextSwitch") { on -> scope.launch { saved { it.copy(suggestNext = on) } } }
            SectionLabel("Privacy", Modifier.padding(horizontal = 4.dp))
            SwitchRow("Lock the app", "Ask for your fingerprint or screen lock when Talaria opens.", settings.appLock, "appLockSwitch") { on ->
                val save = { scope.launch { graph.lock.unlockedOnce = true; saved { it.copy(appLock = on) } }; Unit }
                if (on && BiometricManager.from(ctx).canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
                    toaster.show("Set a screen lock on your phone first")
                } else if (on) save() else onConfirm(save) // whoever holds the phone can't just turn it off
            }
            // #56: how long away before it asks again.
            if (settings.appLock) Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Ask again after", color = T.text2, fontFamily = Inter, fontSize = 13.sp)
                if (settings.lockAfterS == 0) Text("At once also asks again after picking a photo or a file.", color = T.text3, fontFamily = Inter, fontSize = 12.5.sp)
                @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                androidx.compose.foundation.layout.FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (sec in app.talaria.AppLock.LOCK_AFTER_CHOICES) {
                        val words = when (sec) { 0 -> "At once"; 30 -> "30 seconds"; 60 -> "1 minute"; else -> "5 minutes" }
                        app.talaria.ui.common.SelectChip(words, settings.lockAfterS == sec, { val save = { scope.launch { saved { it.copy(lockAfterS = sec) } }; Unit }; if (sec > settings.lockAfterS) onConfirm(save) else save() }, modifier = Modifier.testTag("lockAfter-$sec"))
                    }
                }
            }

            SectionLabel("Notifications", Modifier.padding(horizontal = 4.dp))
            var canPost by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(app.talaria.notify.Notifier.allowed(ctx)) }
            androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { canPost = app.talaria.notify.Notifier.allowed(ctx); onPauseOrDispose { } }
            if (!canPost) {
                PillButton("Allow notifications", { openPhoneNotifications(ctx) }, filled = true, fill = T.gold, modifier = Modifier.fillMaxWidth(), height = 44.dp, shape = T.row)
            }
            Text(
                "While a task runs, Talaria keeps a quiet notification and tells you when it's done or needs you.",
                color = T.text2, fontFamily = Inter, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(horizontal = 4.dp),
            )
            NotifySettings(graph)

            GetMoreRow(onGetMore)

            SectionLabel("Storage", Modifier.padding(horizontal = 4.dp, vertical = 4.dp))
            PillButton("Clear saved chat previews", { graph.scope.launch(graph.cacheIo) { graph.cache.clear(); graph.store.forgetEndingLines() }; toaster.show("Cleared") },
                modifier = Modifier.fillMaxWidth(), height = 48.dp, shape = T.row)
            Text("Talaria ${BuildConfig.VERSION_NAME}", color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(4.dp))
            Spacer(Modifier.height(16.dp))
        }
    }
}

/**
 * VIS-14: true for the moment after unlocking in which the wing opens and the lock screen still covers the app. Only if it was
 * [shown] (the lock is on, and has been read), and never with "Remove animations". On a clock of its own: no frame has to come for it to end.
 */
@Composable
fun rememberOpening(locked: Boolean, shown: Boolean): Boolean {
    val ctx = LocalContext.current; val still = androidx.compose.runtime.remember(locked) { app.talaria.ui.common.animationsOff(ctx) } // asked at each unlock: it can be switched while the app runs
    var up by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(locked, shown) { if (locked) up = shown else if (up) { kotlinx.coroutines.delay(app.talaria.ui.chat.WING_OPENS_MS.toLong()); up = false } }
    return up && !locked && !still
}

@Composable
fun LockScreen(onUnlock: () -> Unit, problem: Boolean = false, /** Unlocked just now: the wing opens, and nothing here can be tapped any more. */ opening: Boolean = false) {
    androidx.compose.runtime.LaunchedEffect(opening) { if (!opening) onUnlock() } // asked by itself at every lock, also at one while the wing still opens
    val ctx = LocalContext.current
    CentredPage(Alignment.CenterHorizontally) {
        app.talaria.ui.chat.Wings(56.dp, folded = !opening, quiet = true, opens = true)
        Text("Talaria is locked", color = T.text, fontFamily = Inter, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        if (problem) {
            Text(
                "This phone has no screen lock any more, so Talaria can't check it's you. Set a PIN, pattern or fingerprint, then tap Unlock.",
                color = T.text2, fontFamily = Inter, fontSize = 15.sp, lineHeight = 22.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            PillButton("Open security settings", {
                ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }, height = 44.dp)
        }
        Box(Modifier.padding(horizontal = 24.dp)) { GoldButton("Unlock", { if (!opening) onUnlock() }, Modifier.testTag("unlock")) }
    }
}

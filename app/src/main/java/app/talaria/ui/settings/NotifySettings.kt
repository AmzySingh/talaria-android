package app.talaria.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.talaria.AppGraph
import app.talaria.notify.Notifier
import app.talaria.notify.NotifyPrefs
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.launch

/**
 * #132: which notices the owner wants: by kind, quiet after leaving the app, and by agent (§8.1). Sound, lock-screen and the
 * like stay in Android's own settings for each kind; nothing here changes them.
 */
@Composable
fun NotifySettings(graph: AppGraph) {
    val toaster = LocalToaster.current
    val prefs by graph.notifyPrefs.collectAsState()
    val agents by graph.agents.collectAsState()
    fun save(change: (NotifyPrefs) -> NotifyPrefs) {
        graph.scope.launch { try { graph.store.updateNotifyPrefs(change) } catch (_: java.io.IOException) { toaster.show("Couldn't save that.") } }
    }
    // What Android's own settings have turned off, looked at again on the way back from them.
    val ctx = LocalContext.current
    fun off() = listOf(Notifier.CH_ATTENTION, Notifier.CH_DONE).filter { Notifier.turnedOff(ctx, it) }
    var turnedOff by remember { mutableStateOf(off()) }
    LifecycleResumeEffect(Unit) { turnedOff = off(); onPauseOrDispose { } }
    val settings by graph.store.settings.collectAsState(initial = null)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // OUT-9: only while it is true: with the app lock on, notices say no names.
        if (settings?.appLock == false) Text("Commands and chat names can show on your lock screen. Turn on Lock the app to hide them.",
            color = T.text2, fontFamily = Inter, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(horizontal = 4.dp).testTag("notify-lockscreen"))
        NotifySwitch("Approvals and questions", "When a task needs your answer.", prefs.asks, "notify-asks", Notifier.CH_ATTENTION in turnedOff) { on -> save { it.copy(asks = on) } }
        NotifySwitch("Replies", "When a task finishes. With this off you're still told when a task fails.", prefs.replies, "notify-replies", Notifier.CH_DONE in turnedOff) { on -> save { it.copy(replies = on) } }
        NotifySwitch("Helper agents", "When a helper the agent started finishes, while the task goes on.", prefs.helpers, "notify-helpers", Notifier.CH_DONE in turnedOff) { on -> save { it.copy(helpers = on) } }
        NotifySwitch(
            "Quiet after I leave the app",
            "For 5 minutes after you leave Talaria, replies and helpers arrive without sound. Approvals, questions and failures still sound.",
            prefs.quietAfterApp, "notify-quiet",
        ) { on -> save { it.copy(quietAfterApp = on) } }
        val switches = agents.filter { agents.size > 1 || it.id in prefs.mutedAgents }
        if (switches.isNotEmpty()) Text("By agent", color = T.text2, fontFamily = Inter, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp, top = 6.dp).semantics { heading() })
        for (a in switches) {
            // EYES-4: off, it is more than chatter that goes.
            NotifySwitch("From ${a.name}", if (a.id !in prefs.mutedAgents) "Notices from this agent." else "Nothing from ${a.name}, not even approvals or failures.", a.id !in prefs.mutedAgents, "notify-agent-${a.id}") { on ->
                save { p -> p.copy(mutedAgents = if (on) p.mutedAgents - a.id else p.mutedAgents + a.id) }
            }
        }
        Column(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).background(T.surface, T.row).border(1.dp, T.lineSoft, T.row).clip(T.row)
                .clickable(role = Role.Button, onClickLabel = "Open the phone's settings") { openPhoneNotifications(ctx) }.testTag("notify-phone")
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text("Sound and lock screen", color = T.text, fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text("In your phone's settings, for each kind of notice.", color = T.text3, fontFamily = Inter, fontSize = 13.sp)
        }
    }
}

/** Android's own page for this app's notices. */
internal fun openPhoneNotifications(ctx: android.content.Context) {
    ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, ctx.packageName)
        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** [off]: Android's settings keep this kind from showing, whatever the switch says. */
@Composable
private fun NotifySwitch(title: String, words: String, checked: Boolean, tag: String, off: Boolean = false, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).background(T.surface, T.row).border(1.dp, T.lineSoft, T.row).clip(T.row)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange).testTag(tag)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = T.text, fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(words, color = T.text3, fontFamily = Inter, fontSize = 13.sp)
            if (off) Text("Turned off in your phone's settings.", color = T.gold, fontFamily = Inter, fontSize = 13.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(checkedThumbColor = T.onGold, checkedTrackColor = T.gold, uncheckedThumbColor = T.text3, uncheckedTrackColor = T.surface2, uncheckedBorderColor = T.lineStrong),
        )
    }
}

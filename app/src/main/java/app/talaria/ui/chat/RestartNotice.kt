package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.talaria.ui.common.PillButton
import app.talaria.ui.theme.T

/** The agent restarted under the task, which never goes on by itself. [steps]: finished before that, as far as the phone saw. [waiting]: tapped, and the agent is being asked. */
@Composable
internal fun RestartNotice(agentName: String, steps: Int, waiting: Boolean, onContinue: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(T.raised, T.card).border(1.dp, T.lineStrong, T.card).padding(14.dp).testTag("restartNotice"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("$agentName restarted, and this task stopped", style = cardTitle, modifier = Modifier.semantics { heading() })
        Text((if (steps == 0) "" else if (steps == 1) "It had finished 1 step. It isn't undone.\n" else "It had finished $steps steps. They aren't undone.\n") + "It won't go on by itself.", style = cardBody)
        PillButton("Continue from here", onContinue, filled = true, fill = T.gold, height = 48.dp, shape = T.small, enabled = !waiting, modifier = Modifier.fillMaxWidth().testTag("continue"))
    }
}

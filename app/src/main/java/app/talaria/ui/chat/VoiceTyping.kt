package app.talaria.ui.chat

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import app.talaria.AppGraph
import app.talaria.api.Prompt
import app.talaria.chat.ChatModel
import kotlinx.coroutines.launch

/**
 * Voice typing with the phone's own speech screen, which holds the microphone permission (Talaria has none).
 * The words go to whatever the box was for when the mic was tapped, and are never sent by themselves.
 */
@Composable
fun rememberVoiceTyping(onText: (target: Prompt?, text: String) -> Unit, onMissing: () -> Unit): (Prompt?) -> Unit {
    var target by remember { mutableStateOf<Prompt?>(null) }
    // The app can be closed while the speech screen is open: an answer belongs to its question by these two alone.
    var id by rememberSaveable { mutableStateOf<String?>(null) }
    var generation by rememberSaveable { mutableStateOf<Int?>(null) }
    val give by rememberUpdatedState(onText)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val said = r.data?.takeIf { r.resultCode == Activity.RESULT_OK }?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!said.isNullOrBlank()) give(target ?: id?.let { Prompt(Prompt.Kind.Clarify, it, generation) }, said)
    }
    return { t ->
        target = t; id = t?.id; generation = t?.generation
        try {
            launcher.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
        } catch (_: ActivityNotFoundException) {
            onMissing()
        } catch (_: SecurityException) {
            onMissing()
        }
    }
}

/** The words, added to what is in that box. After a restart they can come before what was saved of it is read: then they wait for that. */
internal fun spoken(graph: AppGraph, model: ChatModel, target: Prompt?, text: String) { graph.scope.launch { graph.drafts.loaded(); model.addSpoken(target, text) } }

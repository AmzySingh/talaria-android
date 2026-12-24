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
import app.talaria.api.Prompt

/**
 * Voice typing with the phone's own speech screen, which holds the microphone permission (Talaria has none).
 * The words go to whatever the box was for when the mic was tapped, and are never sent by themselves.
 */
@Composable
fun rememberVoiceTyping(onText: (target: Prompt?, text: String) -> Unit, onMissing: () -> Unit): (Prompt?) -> Unit {
    val target = remember { mutableStateOf<Prompt?>(null) }
    val give by rememberUpdatedState(onText)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val said = r.data?.takeIf { r.resultCode == Activity.RESULT_OK }?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!said.isNullOrBlank()) give(target.value, said)
    }
    return { t ->
        target.value = t
        try {
            launcher.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
        } catch (_: ActivityNotFoundException) {
            onMissing()
        } catch (_: SecurityException) {
            onMissing()
        }
    }
}

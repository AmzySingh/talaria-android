package app.talaria.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/**
 * For the chat list's model: its coroutines always come back to the main thread after waiting (#59). What a list is laid out
 * from must only change there, or it gives two answers in one pass. On a phone [rememberCoroutineScope] is the main
 * thread's anyway (AndroidUiDispatcher queues through the frame; `Main.immediate` runs at once when already on it);
 * under test it may not be. The composition's frame clock and job stay.
 */
@Composable
fun rememberMainScope(): CoroutineScope = rememberCoroutineScope { Dispatchers.Main.immediate }

package app.talaria.ui

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import app.talaria.ui.chat.QueuedSheet
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

class QueuedSheetTest : UiTest() {
    @Test @Config(qualifiers = "w800dp-h360dp-land-night-xhdpi") fun aLongQueuedMessageLeavesRoomForItsButton() {
        compose.setContent { TalariaTheme { QueuedSheet((1..60).joinToString("\n") { "Line $it" }, onTakeBack = {}, onDismiss = {}) } }; idle()
        val button = compose.onNodeWithTag("queuedTakeBack"); button.assertHeightIsAtLeast(48.dp)
        assertTrue("on the screen", button.fetchSemanticsNode().boundsInWindow.bottom <= with(compose.density) { 360.dp.toPx() })
    }
}

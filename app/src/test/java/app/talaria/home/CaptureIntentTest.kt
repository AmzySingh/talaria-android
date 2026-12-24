package app.talaria.home

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.talaria.MainActivity
import app.talaria.TalariaApp
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 1.11.1 (#118): the app takes the Capture tile's tap as a request for Collected, and only that. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TalariaApp::class)
class CaptureIntentTest {
    private val app get() = ApplicationProvider.getApplicationContext<TalariaApp>()

    @Test fun theTilesTapAsksForCollected() {
        Robolectric.buildActivity(MainActivity::class.java, CaptureTile.intent(app)).create()
        assertNotNull(app.graph.captureRequest.value)
        assertNull("not taken for a notice's tasks sheet", app.graph.tasksRequest.value)
        assertNull(app.graph.shared.value)
    }

    @Test fun replayedFromTheRecentAppsListItIsNot() {
        Robolectric.buildActivity(MainActivity::class.java, CaptureTile.intent(app).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)).create()
        assertNull(app.graph.captureRequest.value)
    }
}

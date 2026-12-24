package app.talaria

import android.app.Application
import android.content.res.Configuration
import app.talaria.ui.theme.T
import kotlinx.coroutines.launch

class TalariaApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        dress(resources.configuration)
        graph.scope.launch { graph.look.collect { dress(resources.configuration) } } // also when no screen is open any more
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        dress(newConfig)
    }

    /** Before anything is drawn, and for notifications while no screen is open. */
    private fun dress(c: Configuration) { T.palette = graph.look.value.palette(phoneDark = c.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES) }
}

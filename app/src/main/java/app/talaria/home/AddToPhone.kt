package app.talaria.home

import android.app.StatusBarManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.TileService
import app.talaria.R

/** EYES-2: Android's own requests to put the widget and the two tiles in place. Each asks the owner; nothing is added without that. */
interface AddToPhone {
    /** How many of the widget are on the home screen. */
    fun widgets(): Int
    /** Asks the home screen for the widget. False: it can't be asked. */
    fun askWidget(): Boolean
    /** Android can be asked for a tile (from 13). */
    val asksTiles: Boolean
    fun askTile(tile: Tile, done: (Answer) -> Unit)

    enum class Tile(val service: Class<out TileService>, val label: Int, val icon: Int) {
        Tasks(TasksTile::class.java, R.string.app_name, R.drawable.ic_stat_talaria), Note(CaptureTile::class.java, R.string.capture_tile, R.drawable.ic_tile_note)
    }
    enum class Answer { Added, Already, No, Failed }
}

class AndroidAddToPhone(private val context: Context) : AddToPhone {
    private val manager get() = runCatching { AppWidgetManager.getInstance(context) }.getOrNull()
    private val widget = ComponentName(context, HomeWidget::class.java)

    override fun widgets(): Int = runCatching { manager?.getAppWidgetIds(widget)?.size }.getOrNull() ?: 0
    override fun askWidget(): Boolean = runCatching { manager?.let { it.isRequestPinAppWidgetSupported && it.requestPinAppWidget(widget, null, null) } }.getOrNull() == true

    override val asksTiles: Boolean get() = Build.VERSION.SDK_INT >= 33
    override fun askTile(tile: AddToPhone.Tile, done: (AddToPhone.Answer) -> Unit) {
        if (Build.VERSION.SDK_INT < 33) return done(AddToPhone.Answer.Failed)
        try {
            val bar = context.getSystemService(StatusBarManager::class.java) ?: return done(AddToPhone.Answer.Failed)
            bar.requestAddTileService(ComponentName(context, tile.service), context.getString(tile.label), Icon.createWithResource(context, tile.icon), context.mainExecutor) { r ->
                if (tile == AddToPhone.Tile.Tasks) TasksTile.refresh(context) // one that was there already gets no onTileAdded
                done(when (r) {
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> AddToPhone.Answer.Added
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> AddToPhone.Answer.Already
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> AddToPhone.Answer.No
                    else -> AddToPhone.Answer.Failed
                })
            }
        } catch (_: RuntimeException) { done(AddToPhone.Answer.Failed) }
    }
}

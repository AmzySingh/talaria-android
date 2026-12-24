package app.talaria.home

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.quicksettings.TileService

/**
 * 1.11.1 (#118): the Quick Settings tile. A tap opens what it says ([homeTarget]), or the app when there is nothing
 * new; on a locked phone, after the phone is unlocked. It says the most urgent thing ("1 needs you"), lit while something does;
 * with the app lock on, only "Talaria". An active tile: Android binds it only when the app asks it to redraw, never on its own.
 */
open class TasksTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        listening = this
        draw()
    }
    override fun onStopListening() { gone(); super.onStopListening() }
    override fun onDestroy() { gone(); super.onDestroy() }
    private fun gone() { if (listening === this) listening = null }

    /** What is true now. */
    private fun draw() {
        val tile = qsTile ?: return
        val look = tileLook(HomeSurfaces.current())
        tile.label = look.label
        tile.subtitle = look.subtitle
        tile.state = look.state
        tile.updateTile()
    }

    /** Just put in place: Android draws an active tile as unavailable until the app has asked for its first drawing. */
    override fun onTileAdded() { super.onTileAdded(); askRedraw() }

    /** Its own step only so a test can see it (as [startCollapsing]). */
    internal open fun askRedraw() = refresh(this)

    override fun onClick() {
        super.onClick()
        // On API 34+, startActivityAndCollapse(PendingIntent) dismisses the keyguard and launches atomically;
        // nesting it inside unlockAndRun races Android 14's bouncer-to-gone transition and drops the launch.
        if (Build.VERSION.SDK_INT >= 34 || !isLocked) open() else unlockAndRun { open() }
    }

    private fun open() {
        val intent = HomeSurfaces.openIntent(this, HomeSurfaces.current().announces)
        if (Build.VERSION.SDK_INT >= 34) startCollapsing(PendingIntent.getActivity(this, 0x7a13, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        else startBefore34(intent)
    }

    /** Android 14 and later. Its own step only so a test can see what it is handed: Robolectric has no Quick Settings to take it. */
    @androidx.annotation.RequiresApi(34)
    internal open fun startCollapsing(pending: PendingIntent) = startActivityAndCollapse(pending)

    /** Before Android 14 there is only the Intent form (the PendingIntent one came in 34). */
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun startBefore34(intent: android.content.Intent) = startActivityAndCollapse(intent)

    companion object {
        /**
         * The one Android listens to now. After a tap Android 16 keeps listening for good, and a new request to redraw then never
         * reaches it: the tile stood there with "1 needs you", also once the app lock was on. So that one draws itself.
         */
        @Volatile private var listening: TasksTile? = null

        /** Draws the tile, or asks Android to let it. Nothing happens if it isn't in the owner's Quick Settings. */
        fun refresh(context: Context) {
            if (listening != null) context.mainExecutor.execute { listening?.draw() }
            try { requestListeningState(context, ComponentName(context, TasksTile::class.java)) } catch (_: RuntimeException) { }
        }
    }
}

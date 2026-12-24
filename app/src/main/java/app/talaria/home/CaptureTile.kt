package app.talaria.home

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.talaria.MainActivity
import app.talaria.R

/**
 * 1.11.1 (#118): the Quick Settings "Quick note" tile (Pocket inbox). A tap opens Collected ready to jot a note or take a photo;
 * on a locked phone, after the phone is unlocked, and with the app lock on, after the app's own lock. It only ever says
 * "Quick note": nothing of what was collected, so it is the same with the app lock on and over the lock screen.
 * Its class name stays: with another, Android would take the tile out of the owner's Quick Settings.
 */
open class CaptureTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        tile.label = getString(R.string.capture_tile)
        tile.icon = android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_tile_note)
        tile.state = Tile.STATE_INACTIVE
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        // On API 34+, startActivityAndCollapse(PendingIntent) dismisses the keyguard and launches atomically;
        // nesting it inside unlockAndRun races Android 14's bouncer-to-gone transition and drops the launch.
        if (Build.VERSION.SDK_INT >= 34 || !isLocked) open() else unlockAndRun { open() }
    }

    private fun open() {
        val intent = intent(this)
        if (Build.VERSION.SDK_INT >= 34) startCollapsing(PendingIntent.getActivity(this, 0x7a14, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        else startBefore34(intent)
    }

    /** Android 14 and later. Its own step only so a test can see what it is handed (as [TasksTile]'s). */
    @androidx.annotation.RequiresApi(34)
    internal open fun startCollapsing(pending: PendingIntent) = startActivityAndCollapse(pending)

    /** Before Android 14 there is only the Intent form. */
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun startBefore34(intent: Intent) = startActivityAndCollapse(intent)

    companion object {
        /** Its own action: never taken for a notice's or a share's intent. Any app may send it; it only opens Collected, behind the app lock. */
        const val ACTION_CAPTURE = "app.talaria.action.CAPTURE"

        fun intent(ctx: Context): Intent = Intent(ctx, MainActivity::class.java).apply {
            action = ACTION_CAPTURE
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
    }
}

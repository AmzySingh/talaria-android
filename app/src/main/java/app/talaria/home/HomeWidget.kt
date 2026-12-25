package app.talaria.home

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import app.talaria.R

/**
 * 1.11.1 (#118): the home-screen widget. Narrow, one wing (VIS-14), open while something waits for a look or works and folded
 * when there's nothing new; wider, what waits in words: the most urgent first ("1 needs you"), the rest under it. A tap opens what
 * it says ([homeTarget]), or the app. With the app lock on, only the folded wing and "Talaria". Home screen only (no lock-screen
 * category), and never updated on a timer: the app redraws it as its own tasks change ([HomeSurfaces]).
 * Any app may send it the update broadcast: that only redraws what the app already shows.
 */
class HomeWidget : AppWidgetProvider() {
    // Only its own placed widgets, never the ids a broadcast names: any app may send one (review r1).
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = drawAll(context, HomeSurfaces.current())

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle?) = drawAll(context, HomeSurfaces.current())

    enum class Size { Tiny, Medium }

    companion object {
        /** Narrower than this (dp), only the wing. */
        const val MEDIUM_FROM_DP = 110
        private const val RC_APP = 0x7a11
        private const val RC_TASKS = 0x7a12

        fun sizeFor(minWidthDp: Int): Size = if (minWidthDp in 1 until MEDIUM_FROM_DP) Size.Tiny else Size.Medium

        /** Every placed widget, with [face]. Nothing when none is placed. */
        fun drawAll(context: Context, face: HomeFace) {
            val manager = runCatching { AppWidgetManager.getInstance(context) }.getOrNull() ?: return
            val ids = runCatching { manager.getAppWidgetIds(ComponentName(context, HomeWidget::class.java)) }.getOrNull() ?: return
            if (ids.isNotEmpty()) draw(context, manager, ids, face)
        }

        fun draw(context: Context, manager: AppWidgetManager, ids: IntArray, face: HomeFace) = ids.forEach { id ->
            val width = runCatching { manager.getAppWidgetOptions(id)?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) }.getOrNull() ?: 0
            try { manager.updateAppWidget(id, views(context, face, sizeFor(width))) } catch (_: RuntimeException) { } // a launcher gone away isn't the app's problem
        }

        fun views(context: Context, face: HomeFace, size: Size): RemoteViews {
            val v = RemoteViews(context.packageName, if (size == Size.Tiny) R.layout.home_widget_tiny else R.layout.home_widget)
            v.setViewVisibility(R.id.widgetWingsOpen, if (face.wingsOpen) View.VISIBLE else View.GONE)
            v.setViewVisibility(R.id.widgetWingsFolded, if (face.wingsOpen) View.GONE else View.VISIBLE)
            if (size == Size.Medium) {
                v.setTextViewText(R.id.widgetHeadline, face.headline)
                v.setTextColor(R.id.widgetHeadline, context.getColor(if (face.urgent) R.color.widget_urgent else R.color.widget_headline))
                v.setTextViewText(R.id.widgetDetail, face.detail)
                v.setViewVisibility(R.id.widgetDetail, if (face.detail.isEmpty()) View.GONE else View.VISIBLE)
            }
            v.setContentDescription(R.id.widgetRoot, face.spoken)
            v.setOnClickPendingIntent(R.id.widgetRoot, open(context, face))
            return v
        }

        fun open(context: Context, face: HomeFace): PendingIntent =
            PendingIntent.getActivity(context, if (face.announces) RC_TASKS else RC_APP, HomeSurfaces.openIntent(context, face.announces),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}

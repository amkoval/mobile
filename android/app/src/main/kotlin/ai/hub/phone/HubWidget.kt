package ai.hub.phone

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.text.format.DateFormat
import android.view.View
import android.widget.RemoteViews
import java.util.Date
import kotlin.concurrent.thread

/** The home-screen widget: how much waits, the first of it, and how old that is. */
class HubWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        update(context)
        val app = context.applicationContext
        val pending: PendingResult? = goAsync()
        thread {
            try {
                Hub.refresh(app)
            } finally {
                pending?.finish()
            }
        }
    }

    companion object {
        fun update(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, HubWidget::class.java))
            if (ids.isNotEmpty()) manager.updateAppWidget(ids, views(context))
        }

        internal fun views(context: Context): RemoteViews {
            val inbox = Hub.cached(context)
            val first = inbox?.waiting?.firstOrNull()
            val problem = when {
                Settings(context).pairing == null -> "Not connected to a hub"
                inbox == null -> "Nothing read yet"
                Settings(context).inboxError != null -> "Hub not reached"
                !inbox.bridgeAlive -> "Home computer offline"
                else -> null
            }
            return RemoteViews(context.packageName, R.layout.widget).apply {
                setTextViewText(R.id.summary, inbox?.summary() ?: "AI Hub")
                setTextViewText(R.id.first, first?.let { "${it.title}: ${it.text.take(300)}" } ?: "Nothing waits for you")
                setTextViewText(R.id.age, listOfNotNull(problem, inbox?.let { "as of ${DateFormat.getTimeFormat(context).format(Date(it.atMs))}" }).joinToString(" · "))
                setTextColor(R.id.age, if (problem != null) Palette.amber else Palette.muted)
                setViewVisibility(R.id.first, if (inbox == null) View.GONE else View.VISIBLE)
                setOnClickPendingIntent(R.id.widget, InboxActivity.open(context))
            }
        }
    }
}

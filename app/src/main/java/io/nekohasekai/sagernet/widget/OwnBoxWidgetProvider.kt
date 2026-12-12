package io.nekohasekai.sagernet.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher

open class OwnBoxWidgetProvider : AppWidgetProvider() {
    companion object {
        const val ACTION_TOGGLE = "com.ownbox.app.widget.ACTION_TOGGLE"
        const val ACTION_REFRESH = "com.ownbox.app.widget.ACTION_REFRESH"

        fun updateWidgets(context: Context) {
            if (SagerNet.application.isBgProcess) {
                OwnBoxWidgetHelper.updateAllWidgets(context)
            } else if (OwnBoxWidgetHelper.hasWidgets(context)) {
                context.sendBroadcast(Intent(context, OwnBoxWidgetActionReceiver::class.java).setAction(ACTION_REFRESH))
            }
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) =
        refreshAsync(context)

    override fun onDeleted(context: Context, appWidgetIds: IntArray) = refreshAsync(context)
}

internal fun BroadcastReceiver.refreshAsync(context: Context) {
    val pending = goAsync()
    runOnDefaultDispatcher {
        try {
            OwnBoxWidgetProvider.updateWidgets(context.applicationContext)
        } finally {
            pending.finish()
        }
    }
}

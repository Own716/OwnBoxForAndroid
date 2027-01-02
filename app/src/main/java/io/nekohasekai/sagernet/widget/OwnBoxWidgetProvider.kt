// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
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

    override fun onAppWidgetOptionsChanged(
        context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle
    ) = refreshAsync(context)

    override fun onDeleted(context: Context, appWidgetIds: IntArray) = refreshAsync(context)
}

internal fun BroadcastReceiver.refreshAsync(context: Context, intent: Intent? = null) {
    val pending = goAsync()
    runOnDefaultDispatcher {
        try {
            OwnBoxWidgetHelper.updateAllWidgets(context.applicationContext, WidgetExit.from(intent))
        } finally {
            pending.finish()
        }
    }
}

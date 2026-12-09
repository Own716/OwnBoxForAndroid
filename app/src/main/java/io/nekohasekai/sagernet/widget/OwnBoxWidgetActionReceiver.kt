package io.nekohasekai.sagernet.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class OwnBoxWidgetActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == OwnBoxWidgetHelper.ACTION_TOGGLE) {
            OwnBoxWidgetHelper.handleToggle(context)
        }
    }
}

// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.nekohasekai.sagernet.bg.ServiceToggleActivity

class OwnBoxWidgetActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            OwnBoxWidgetProvider.ACTION_REFRESH -> refreshAsync(context, intent)
            // PendingIntents retained by launchers during an in-place upgrade.
            OwnBoxWidgetProvider.ACTION_TOGGLE -> ServiceToggleActivity.toggle(context, fromWidget = true)
        }
    }
}

package io.nekohasekai.sagernet.ui

import android.content.Context
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup

internal fun ProxyEntity.typeLabel(context: Context): String = when (type) {
    ProxyEntity.TYPE_CHAIN -> context.getString(R.string.proxy_chain)
    ProxyEntity.TYPE_BALANCER -> context.getString(R.string.balancer)
    else -> displayType()
}

// Use the current screen's language only for the generated fallback name.
internal fun ProxyGroup.groupLabel(context: Context): String =
    name?.takeIf { it.isNotBlank() } ?: context.getString(R.string.group_default)

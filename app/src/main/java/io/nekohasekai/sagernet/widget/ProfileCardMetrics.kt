// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.widget

import java.util.Locale

/** Keep directions in the same order, but never mix byte totals with bit rates. */
internal object ProfileCardMetrics {
    inline fun traffic(tx: Long, rx: Long, formatBytes: (Long) -> String): String? {
        if (tx <= 0 && rx <= 0) return null
        return "↑${formatBytes(tx.coerceAtLeast(0))}  ↓${formatBytes(rx.coerceAtLeast(0))}"
    }

    fun rates(upload: Long, download: Long): String? {
        if (upload <= 0 && download <= 0) return null
        fun value(bits: Long) = String.format(Locale.ROOT, "%.1f", bits / 1_000_000.0)
        return buildString {
            if (upload > 0) append("↑").append(value(upload))
            if (download > 0) {
                if (isNotEmpty()) append(' ')
                append("↓").append(value(download))
            }
            append(" Mbps")
        }
    }
}

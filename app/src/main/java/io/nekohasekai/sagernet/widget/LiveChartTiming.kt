package io.nekohasekai.sagernet.widget

// While samples are fresh the chart is anchored to the latest sample.
internal fun liveWindowEnd(latest: Long, now: Long): Long =
    if (latest > 0L && now - latest <= 3_500L) latest else now

internal fun needsLiveChartTick(latest: Long, now: Long, drawnEnd: Long, span: Long): Boolean =
    latest > 0L && drawnEnd - latest <= span && drawnEnd != liveWindowEnd(latest, now)

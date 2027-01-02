// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.widget

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.text.format.DateFormat
import android.text.format.Formatter
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.aidl.LiveStatsBatch
import io.nekohasekai.sagernet.bg.LiveSeries
import java.text.BreakIterator
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * The desktop's LiveChart (src/ui/widget/LiveChart.cpp) over one [LiveSeries]: a line per row × column across a time
 * window, each bucket at the peak of its points when the window holds more points than the plot has room for,
 * monotone smoothing, gaps as breaks, stopped stretches hatched, profile events flagged, and a crosshair with a value
 * card that follows a touch. Compact is the desktop sparkline: no time axis, events or pills, the ceiling and zero
 * inside a tinted panel. The legend and the window choice are the screen's own views.
 */
class LiveChartView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    /** A measured thing; [fields] holds its [LiveSeries] field per column. */
    class Row(val key: String, val label: String, val color: Int, val wash: Boolean, val fields: IntArray)

    /** A measure: [dashed] lines; [wash] fills under the lines of washed rows. */
    class Column(val key: String, val arrow: String, val dashed: Boolean, val wash: Boolean)

    /** A profile event; [kind] is a LiveStatsBatch.MARKER_* value. */
    class Marker(val t: Long, val kind: Int, val text: String)

    class Scale(val top: Double, val step: Double, val label: (Double) -> String)

    interface Axis {
        fun format(value: Double): String
        fun scale(peak: Double): Scale
    }

    private class MarkerItem {
        var kind = 0
        var x = 0f
        var text = ""
        var lines: List<String> = emptyList()
        var hasFlag = false
        val flag = RectF()
    }

    /** [text] and [width] are for the tick at [wall] in [seconds] form. */
    private class AxisLabel {
        var wall = Long.MIN_VALUE
        var seconds = false
        var x = 0f
        var text = ""
        var width = 0f
    }

    private class CardLine(
        val kind: Int,
        val row: Int,
        val focus: Boolean,
        val text: String,
        val values: Int,
        val markerKind: Int = -1,
        val noteFirst: Boolean = false,
    )

    companion object {
        private const val MAX_GRID_LINES = 24
        private const val CARD_ROW = 0
        private const val CARD_TOTAL = 1
        private const val CARD_NOTE = 2

        /** The desktop palette: ThemeTokens chartSeries[0] and chartContext, RuntimeStatsWidget's core colour. */
        private const val SERIES_BLUE = 0xFF2A78D6.toInt()
        private const val CONTEXT_GREY = 0xFF7D8796.toInt()
        private const val CORE_GREEN = 0xFF34C98A.toInt()

        private fun niceStep(x: Double): Double {
            if (!(x > 0)) return 1.0
            val m = 10.0.pow(floor(log10(x)))
            val n = x / m
            return (if (n <= 1) 1.0 else if (n <= 2) 2.0 else if (n <= 2.5) 2.5 else if (n <= 5) 5.0 else 10.0) * m
        }

        private var trimmedLocale: Locale? = null
        private val trimmedFormats = arrayOfNulls<NumberFormat>(2)

        /** [decimals] is 0 or 1. Main thread only: the formats are shared. */
        private fun trimmed(value: Double, decimals: Int): String {
            val locale = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                Locale.getDefault(Locale.Category.FORMAT)
            } else {
                Locale.getDefault()
            }
            if (locale != trimmedLocale) {
                trimmedLocale = locale
                trimmedFormats.fill(null)
            }
            val format = trimmedFormats[decimals] ?: NumberFormat.getInstance(locale).apply {
                maximumFractionDigits = decimals
                minimumFractionDigits = 0
                isGroupingUsed = false
            }.also { trimmedFormats[decimals] = it }
            return format.format(value)
        }

        /** Steps in the unit [Formatter] shows (1000-based since Android 8, 1024 before), as liveChartUnitAxis picks them. */
        private fun unitAxis(floorValue: Double, formatter: (Double) -> String, labeler: (Double) -> String): Axis {
            val base = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) 1000.0 else 1024.0
            val largest = base.pow(3)
            return object : Axis {
                override fun format(value: Double) = formatter(value)

                override fun scale(peak: Double): Scale {
                    var v = max(peak, floorValue)
                    var unit = 1.0
                    while (v >= base && unit < largest) {
                        v /= base
                        unit *= base
                    }
                    while (true) {
                        val step = niceStep(v / 4)
                        val top = ceil(v / step - 1e-9) * step
                        if (top >= 1000 && unit < largest) {
                            v /= base
                            unit *= base
                            continue
                        }
                        return Scale(top * unit, step * unit, labeler)
                    }
                }
            }
        }

        /** Bytes per second, as the stats bar shows them. */
        fun rateAxis(context: Context): Axis {
            val base = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) 1000.0 else 1024.0
            return unitAxis(
                base,
                { context.getString(R.string.speed, Formatter.formatFileSize(context, it.roundToLong())) },
                { context.getString(R.string.speed, Formatter.formatShortFileSize(context, it.roundToLong())) },
            )
        }

        fun bytesAxis(context: Context): Axis {
            val base = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) 1000.0 else 1024.0
            return unitAxis(
                base * base,
                { Formatter.formatFileSize(context, it.roundToLong()) },
                { Formatter.formatShortFileSize(context, it.roundToLong()) },
            )
        }

        fun percentAxis(): Axis = object : Axis {
            override fun format(value: Double) = trimmed(value, if (value < 10) 1 else 0) + "%"

            override fun scale(peak: Double): Scale {
                val v = max(peak, 5.0)
                val step = niceStep(v / 4)
                return Scale(min(100.0, ceil(v / step - 1e-9) * step), step) { trimmed(it, 1) + "%" }
            }
        }

        fun countAxis(): Axis = object : Axis {
            override fun format(value: Double) = trimmed(value, 0)

            override fun scale(peak: Double): Scale {
                val v = max(peak, 4.0)
                val step = max(1.0, niceStep(v / 4).let { if (it == 2.5) 2.0 else it })
                return Scale(ceil(v / step - 1e-9) * step, step) { trimmed(it, 0) }
            }
        }

        private fun surfaceOf(context: Context): Int =
            ColorUtils.setAlphaComponent(ContextCompat.getColor(context, R.color.panel_surface), 255)

        private fun groundOf(context: Context): Int =
            ColorUtils.setAlphaComponent(ContextCompat.getColor(context, R.color.panel_ground), 255)

        /** The theme's primary when it has a hue (the white and black themes do not), else the desktop blue. */
        fun proxyColor(context: Context): Int {
            val primary = MaterialColors.getColor(context, R.attr.colorPrimary, SERIES_BLUE)
            val hsl = FloatArray(3)
            ColorUtils.colorToHSL(primary, hsl)
            val chromatic = hsl[1] >= 0.3f && hsl[2] in 0.2f..0.8f
            return separate(if (chromatic) primary else SERIES_BLUE, groundOf(context), 3.0)
        }

        fun directColor(context: Context): Int = separate(CONTEXT_GREY, groundOf(context), 3.0)

        fun coreColor(context: Context): Int = separate(CORE_GREEN, groundOf(context), 3.0)

        fun cpuColor(context: Context): Int =
            separate(ContextCompat.getColor(context, R.color.panel_teal), groundOf(context), 3.0)

        fun ramColor(context: Context): Int =
            separate(ContextCompat.getColor(context, R.color.panel_blue), groundOf(context), 3.0)

        fun connectionsColor(context: Context): Int =
            separate(ContextCompat.getColor(context, R.color.panel_amber), groundOf(context), 3.0)

        /** ThemeManager's separate(): walks the lightness away from [surface] until the contrast reaches [target]. */
        private fun separate(color: Int, surface: Int, target: Double): Int {
            val darker = ColorUtils.calculateLuminance(surface) > 0.5
            val hsl = FloatArray(3)
            ColorUtils.colorToHSL(color, hsl)
            var c = ColorUtils.setAlphaComponent(color, 255)
            repeat(24) {
                if (ColorUtils.calculateContrast(c, surface) >= target) return c
                val next = (hsl[2] + if (darker) -10f / 255 else 10f / 255).coerceIn(0f, 1f)
                if (next == hsl[2]) return c
                hsl[2] = next
                c = ColorUtils.HSLToColor(hsl)
            }
            return c
        }

        /** ShortDisplayName: at most [max] graphemes, so a leading flag emoji is never cut in half. */
        fun shortName(name: String, max: Int = 15): String {
            if (name.length <= max) return name
            val breaks = BreakIterator.getCharacterInstance()
            breaks.setText(name)
            var cut = 0
            for (i in 0 until max - 1) {
                val next = breaks.next()
                if (next == BreakIterator.DONE) return name
                cut = next
            }
            val end = breaks.next()
            if (end == BreakIterator.DONE || end == name.length) return name
            return name.substring(0, cut).trim() + "…"
        }
    }

    // ------------------------------------------------------------------------------------------------ style

    private val density = resources.displayMetrics.density
    private fun dp(value: Float) = value * density
    private fun sp(value: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)
    private fun withAlpha(color: Int, alpha: Int) = ColorUtils.setAlphaComponent(color, alpha)

    private val surface = surfaceOf(context)
    private val panelGround = ColorUtils.setAlphaComponent(ContextCompat.getColor(context, R.color.panel_ground), 255)
    private val panelLine = ContextCompat.getColor(context, R.color.panel_line)
    private val ink = ContextCompat.getColor(context, R.color.panel_ink)
    private val cInk2 = withAlpha(ink, 212)
    private val cMuted = ContextCompat.getColor(context, R.color.panel_muted)
    private val cGrid = withAlpha(ink, 26)
    private val cAxis = withAlpha(ink, 64)
    private val cBorder = panelLine
    private val cHairline = withAlpha(ink, 96)
    private val cStopped = withAlpha(ink, 10)
    private val cHatch = withAlpha(ink, 28)
    private val gridStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cGrid
        strokeWidth = dp(0.9f)
        pathEffect = DashPathEffect(floatArrayOf(dp(3f), dp(3f)), 0f)
    }
    private val cFocus = withAlpha(ink, 18)
    private val cLabel = withAlpha(cMuted, 220)
    private val panelClipPath = Path()
    private val washShaders = HashMap<Int, LinearGradient>()
    private var washShaderTop = Float.NaN
    private var washShaderBottom = Float.NaN
    private var washShaderCompact = false
    private var haloBg = surface

    private val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private fun textPaint(size: Float, face: Typeface = Typeface.DEFAULT) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(size)
        typeface = face
    }

    private val pBase = textPaint(12f)
    private val pBold = textPaint(12f, Typeface.DEFAULT_BOLD)
    private val pSmall = textPaint(11f)
    private val pSmallMedium = textPaint(11f, medium)
    private val pSmallBold = textPaint(11f, Typeface.DEFAULT_BOLD)
    private val pFlag = textPaint(10.5f, medium)
    private val pLabel = textPaint(10f)
    private val pTitle = textPaint(14f, Typeface.DEFAULT_BOLD)
    private val cEventStart = cpuColor(context)
    private val cEventSwitch = proxyColor(context)
    private val cEventStop = directColor(context)
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(3f)
        strokeJoin = Paint.Join.ROUND
        color = surface
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val glowLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        strokeWidth = dp(5f)
    }
    private val ringStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.75f)
    }
    private val crosshairV = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = withAlpha(ink, 112)
        pathEffect = DashPathEffect(floatArrayOf(dp(3f), dp(3f)), 0f)
    }
    private val crosshairH = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.8f)
        color = withAlpha(ink, 60)
        pathEffect = DashPathEffect(floatArrayOf(dp(3f), dp(3f)), 0f)
    }
    private val eventLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.1f)
        pathEffect = DashPathEffect(floatArrayOf(dp(2.5f), dp(3f)), 0f)
    }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val flat = Paint().apply { style = Paint.Style.FILL }
    private val dashUp = DashPathEffect(floatArrayOf(dp(4f), dp(4.5f)), 0f)
    private val metrics = Paint.FontMetrics()
    private val hairline = dp(1f)

    private fun textHeight(paint: Paint): Float {
        paint.getFontMetrics(metrics)
        return metrics.descent - metrics.ascent
    }

    private val pillH = textHeight(pSmallBold) + dp(4f)
    private val axisH = max(dp(22f), pillH + dp(6f))
    private val flagLineH = max(dp(14f), textHeight(pFlag) + dp(1.5f))
    private val cardRowH = max(dp(19f), textHeight(pBase) + dp(3f))
    private val compactRowH = max(dp(16f), textHeight(pSmall) + dp(2f))
    private val noteRowH = max(dp(16f), textHeight(pSmall) + dp(2f))
    private val messageLineH = max(dp(17f), textHeight(pBase) + dp(1f))
    private val messageTitleH = max(dp(20f), textHeight(pTitle) + dp(3f))

    private val totalText = context.getString(R.string.live_graph_total)
    private val stoppedText = context.getString(R.string.live_graph_stopped)
    private val stoppedWidth = pSmallMedium.measureText(stoppedText)
    private val emptyTitle = context.getString(R.string.live_graph_waiting)
    private val emptyBody = context.getString(R.string.live_graph_waiting_body)
    private val hiddenTitle = context.getString(R.string.live_graph_all_hidden)
    private val hiddenBody = context.getString(R.string.live_graph_all_hidden_body)

    private val is24 = DateFormat.is24HourFormat(context)
    private val clockSeconds = SimpleDateFormat(if (is24) "HH:mm:ss" else "h:mm:ss", Locale.getDefault())
    private val clockMinutes = SimpleDateFormat(if (is24) "HH:mm" else "h:mm", Locale.getDefault())
    private val date = Date()

    private fun clock(wallMs: Long, seconds: Boolean): String {
        date.time = wallMs
        return (if (seconds) clockSeconds else clockMinutes).format(date)
    }

    // ------------------------------------------------------------------------------------------------ configuration

    private var rows: List<Row> = emptyList()
    private var rowNames: Array<String> = emptyArray()
    private var columns: List<Column> = emptyList()
    private var axis: Axis = percentAxis()
    private var compact = false
    private var withEvents = false

    var data: LiveSeries? = null
    var markers: List<Marker> = emptyList()

    internal fun updateSnapshot(connected: Boolean, events: List<Marker>, now: Long, pointsChanged: Boolean) {
        val changed = pointsChanged || running != connected || markers !== events
        running = connected
        markers = events
        val latest = data?.latestTime ?: 0L
        // Once a point goes stale the time axis keeps moving until the last
        // point leaves this window. Scale animation schedules its own frames.
        if (changed || isScrubActive || needsLiveChartTick(latest, now, viewEnd, windowMs)) invalidate()
    }

    /** The core runs now: an open stopped stretch ends at the window's end only while it does not. */
    var running = false
    var windowMs = 120_000L
    var tickMs = 30_000L
    var pointIntervalMs = 1000L
    var smooth = true
    var showMarkers = true
    var hiddenRows: Set<String> = emptySet()
    var hiddenColumns: Set<String> = emptySet()

    // Series are rows × columns, row-major.
    private var ns = 0
    private var seriesRow = IntArray(0)
    private var seriesColumn = IntArray(0)
    private var seriesField = IntArray(0)
    private var seriesOn = BooleanArray(0)
    private var drawOrder = IntArray(0)

    /** [events]: stopped stretches and profile events (never in [compact]). */
    fun setup(rows: List<Row>, columns: List<Column>, axis: Axis, compact: Boolean = false, events: Boolean = false) {
        this.rows = rows
        rowNames = Array(rows.size) { shortName(rows[it].label) }
        this.columns = columns
        this.axis = axis
        this.compact = compact
        withEvents = events && !compact
        val nc = columns.size
        ns = rows.size * nc
        seriesRow = IntArray(ns) { it / nc }
        seriesColumn = IntArray(ns) { it % nc }
        seriesField = IntArray(ns) { rows[it / nc].fields.getOrElse(it % nc) { -1 } }
        seriesOn = BooleanArray(ns)
        // Later rows under earlier ones, dashed under solid.
        drawOrder = (0 until ns).sortedWith(
            compareByDescending<Int> { seriesRow[it] }.thenByDescending { columns[seriesColumn[it]].dashed }
        ).toIntArray()
        bucketSeries = -1
        resetView()
    }

    /** Drops the crosshair and the eased scale, e.g. after the history was cleared. */
    fun resetView() {
        anchorSet = false
        ap = -1
        apSeries = -1
        drawnTop = Double.NaN
        invalidate()
    }

    var onScrubChanged: ((Boolean, Long) -> Unit)? = null

    val isScrubActive: Boolean
        get() = anchorSet && ap >= 0

    fun scrubbedValueForField(field: Int): Float {
        if (!valid || !anchorSet || ap < 0 || ap >= nb) return Float.NaN
        for (j in 0 until ns) {
            if (seriesField[j] == field) return valueAt(ap, j)
        }
        return Float.NaN
    }

    fun setExternalAnchor(active: Boolean, timeMs: Long) {
        if (!active) {
            if (anchorSet) {
                anchorSet = false
                ap = -1
                apSeries = -1
                invalidate()
            }
            return
        }
        if (!anchorSet || anchorT != timeMs) {
            anchorSet = true
            anchorT = timeMs
            if (valid && nb > 0) {
                resolveAnchor(fromDraw = false)
            }
            invalidate()
        }
    }

    // ------------------------------------------------------------------------------------------------ state

    private val plot = RectF()
    private val panel = RectF()
    private val rect = RectF()
    private var viewEnd = 0L
    private var viewStart = 0L
    private var viewSpan = 1L
    private var kms = 1000L
    private var wallOffset = 0L
    private var scaleTop = 1.0
    private var drawnTop = Double.NaN
    private var lastFrame = 0L
    private var allHidden = false
    private var valid = false

    private var bucketCap = 0
    private var bucketSeries = -1
    private var nb = 0
    private var bucketKey = LongArray(0)
    private var bucketFrom = LongArray(0)
    private var bucketTo = LongArray(0)
    private var bucketTx = LongArray(0)
    private var bucketX = FloatArray(0)
    private var bucketN = IntArray(0)
    private var bucketBrk = BooleanArray(0)
    private var bucketMax = FloatArray(0)
    private var bucketTotal = FloatArray(0)
    private var sums = DoubleArray(0)
    private var xs = FloatArray(0)
    private var ys = FloatArray(0)
    private var slopes = FloatArray(0)
    private var tangents = FloatArray(0)
    private val linePath = Path()
    private val fillPath = Path()
    private val markerItems = ArrayList<MarkerItem>()
    private val placedFlags = ArrayList<RectF>()
    private var markerCount = 0
    private val axisLabels = ArrayList<AxisLabel>()
    private var axisCount = 0
    private val startedFlags = HashMap<String, String>()
    private val switchedFlags = HashMap<String, String>()
    private var stoppedFlag: String? = null
    private var lastScale: Scale? = null
    private var scaleAxis: Axis? = null
    private var scalePeak = Double.NaN
    private val gridLabels = arrayOfNulls<String>(MAX_GRID_LINES)
    private var topLabel: String? = null
    private val cardLines = ArrayList<CardLine>()
    private val cardValues = ArrayList<String>()
    private val cardColumns = ArrayList<Int>()

    private var anchorSet = false
    private var anchorT = 0L
    private var anchorRow = -1
    private var anchorColumn = -1
    private var ap = -1
    private var apSeries = -1

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var scrubbing = false
    private var hadAnchor = false

    private fun ensureBuckets(capacity: Int) {
        if (capacity <= bucketCap && bucketSeries == ns) return
        bucketCap = max(capacity, bucketCap)
        bucketSeries = ns
        val nc = max(1, columns.size)
        bucketKey = LongArray(bucketCap)
        bucketFrom = LongArray(bucketCap)
        bucketTo = LongArray(bucketCap)
        bucketTx = LongArray(bucketCap)
        bucketX = FloatArray(bucketCap)
        bucketN = IntArray(bucketCap)
        bucketBrk = BooleanArray(bucketCap)
        bucketMax = FloatArray(bucketCap * max(1, ns))
        bucketTotal = FloatArray(bucketCap * nc)
        sums = DoubleArray(nc)
        xs = FloatArray(bucketCap)
        ys = FloatArray(bucketCap)
        slopes = FloatArray(bucketCap)
        tangents = FloatArray(bucketCap)
    }

    private fun xOf(t: Long): Float = plot.right - (viewEnd - t).toFloat() / viewSpan * plot.width()

    private fun yOf(v: Double): Float {
        var f = v / scaleTop
        if (compact) f = f.coerceIn(0.0, 1.0)
        return plot.bottom - (f * plot.height()).toFloat()
    }

    private fun valueAt(bucket: Int, series: Int): Float = bucketMax[bucket * ns + series]

    // ------------------------------------------------------------------------------------------------ data

    private fun prepare(series: LiveSeries?): Boolean {
        nb = 0
        if (series == null || series.size == 0 || ns == 0) return false
        val interval = max(1L, pointIntervalMs)
        // The desktop puts a bucket on every other pixel at 96 dpi.
        val slots = max(1f, plot.width() / density / 2)
        val perBucket = max(1L, ceil(viewSpan.toDouble() / interval / slots).toLong())
        kms = perBucket * interval
        ensureBuckets(series.capacity)
        buildBuckets(series, perBucket == 1L)
        // Only the lead-in point before the window, nothing inside it.
        if (nb > 0 && bucketX[nb - 1] < plot.left) nb = 0
        return nb > 0
    }

    private fun buildBuckets(series: LiveSeries, perPoint: Boolean) {
        val nc = columns.size
        val gapMs = max(20_000L, (pointIntervalMs * 2.5).toLong())
        var prevT = 0L
        var i = max(0, series.lowerBound(viewStart - kms) - 1)
        while (i < series.size) {
            val t = series.time(i)
            if (t > viewEnd) break
            // Keys are absolute time, not buffer positions, so a bucket keeps its points as new ones arrive.
            val key = if (perPoint) t else t.floorDiv(kms)
            val gap = nb > 0 && t - prevT > gapMs
            if (nb == 0 || gap || bucketKey[nb - 1] != key) {
                if (nb == bucketCap) break
                bucketKey[nb] = key
                bucketFrom[nb] = t
                bucketN[nb] = 0
                bucketBrk[nb] = gap
                bucketMax.fill(Float.NaN, nb * ns, nb * ns + ns)
                bucketTotal.fill(Float.NaN, nb * nc, nb * nc + nc)
                nb++
            }
            val b = nb - 1
            bucketTo[b] = t
            bucketN[b]++
            sums.fill(Double.NaN)
            for (j in 0 until ns) {
                val field = seriesField[j]
                if (field < 0) continue
                val v = series.value(field, i)
                if (v.isNaN()) continue
                val k = b * ns + j
                if (!(bucketMax[k] >= v)) bucketMax[k] = v
                val c = seriesColumn[j]
                sums[c] = if (sums[c].isNaN()) v.toDouble() else sums[c] + v
            }
            for (c in 0 until nc) {
                val k = b * nc + c
                if (!sums[c].isNaN() && !(bucketTotal[k] >= sums[c])) bucketTotal[k] = sums[c].toFloat()
            }
            prevT = t
            i++
        }
        for (b in 0 until nb) {
            bucketTx[b] = bucketFrom[b] + (bucketTo[b] - bucketFrom[b]) / 2
            bucketX[b] = xOf(bucketTx[b])
        }
    }

    private fun peak(): Double {
        var peak = 0f
        for (j in 0 until ns) {
            if (!seriesOn[j]) continue
            for (b in 0 until nb) {
                val v = valueAt(b, j)
                if (v > peak) peak = v
            }
        }
        return peak.toDouble()
    }

    // ------------------------------------------------------------------------------------------------ drawing

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = SystemClock.elapsedRealtime()
        wallOffset = System.currentTimeMillis() - now
        val series = data
        val latest = if (series != null && series.size > 0) series.latestTime else 0L
        viewEnd = liveWindowEnd(latest, now)
        viewSpan = max(1L, windowMs)
        viewStart = viewEnd - viewSpan
        for (j in 0 until ns) {
            seriesOn[j] = rows[seriesRow[j]].key !in hiddenRows && columns[seriesColumn[j]].key !in hiddenColumns
        }
        allHidden = seriesOn.none { it }
        if (compact) drawCompact(canvas, series) else drawFull(canvas, series)
    }

    private fun drawFull(canvas: Canvas, series: LiveSeries?) {
        valid = false
        haloBg = if (background != null) panelGround else surface
        val padL = paddingLeft.toFloat()
        val padT = paddingTop.toFloat()
        val padR = paddingRight.toFloat()
        val padB = paddingBottom.toFloat()
        val innerW = (width - padL - padR).coerceAtLeast(0f)
        val gutter = min(innerW * 0.31f, pSmall.measureText("999 MB/s") + dp(12f))
        plot.set(
            padL + gutter,
            padT + max(dp(10f), textHeight(pSmall) / 2),
            width - padR - dp(10f),
            height - padB - axisH,
        )
        if (plot.width() < dp(40f) || plot.height() < dp(24f)) return
        if (!prepare(series)) {
            drawMessage(canvas, emptyTitle, emptyBody)
            return
        }
        val scale = scaleFor(peak())
        val target = if (scale.top > 0) scale.top else 1.0
        val frame = SystemClock.uptimeMillis()
        val dt = if (lastFrame > 0L) min(100L, frame - lastFrame) else 16L
        lastFrame = frame
        var animating = false
        if (drawnTop.isNaN()) {
            drawnTop = target
        } else {
            val diff = target - drawnTop
            if (abs(diff) > target * 0.003) {
                drawnTop += diff * (1 - exp(-dt / 50.0))
                animating = true
            } else {
                drawnTop = target
            }
        }
        scaleTop = drawnTop

        drawGrid(canvas, scale)
        if (withEvents) drawBands(canvas)
        val flags = withEvents && showMarkers
        if (flags) {
            layoutMarkers()
            for (k in 0 until markerCount) {
                val item = markerItems[k]
                eventLinePaint.color = if (item.kind == LiveStatsBatch.MARKER_STOPPED) {
                    cHairline
                } else {
                    withAlpha(accentOf(item.kind), 108)
                }
                canvas.drawLine(item.x, plot.top, item.x, plot.bottom, eventLinePaint)
            }
        }
        drawSeries(canvas)
        if (flags) drawFlags(canvas)
        valid = true
        resolveAnchor()
        val crossX = if (ap >= 0 && !allHidden) bucketX[ap].roundToInt().toFloat() else Float.NaN
        drawTimeAxis(canvas, crossX)
        if (allHidden) drawMessage(canvas, hiddenTitle, hiddenBody) else drawOverlay(canvas)
        if (animating) postInvalidateOnAnimation()
    }

    private fun drawCompact(canvas: Canvas, series: LiveSeries?) {
        valid = false
        haloBg = panelGround
        val inset = dp(0.5f)
        val corner = dp(12f)
        panel.set(inset, inset, width - inset, height - inset)
        if (panel.width() <= dp(4f) || panel.height() <= dp(4f)) return
        fill.shader = null
        fill.color = panelGround
        canvas.drawRoundRect(panel, corner, corner, fill)
        border.color = panelLine
        canvas.drawRoundRect(panel, corner, corner, border)

        val padY = dp(3f)
        val strip = min(textHeight(pLabel) + dp(2f), (panel.height() - padY * 2) / 3)
        val padX = dp(10f)
        plot.set(panel.left + padX, panel.top + padY + strip, panel.right - padX, panel.bottom - padY - strip)
        if (plot.width() <= 1f || plot.height() <= 1f) return
        canvas.drawLine(plot.left, plot.top, plot.right, plot.top, gridStroke)
        flat.color = cGrid
        canvas.drawRect(plot.left, plot.bottom.roundToInt().toFloat(), plot.right, plot.bottom.roundToInt().toFloat() + hairline, flat)

        val hasData = prepare(series)
        val scale = scaleFor(peak())
        scaleTop = if (scale.top > 0) scale.top else 1.0
        drawnTop = scaleTop
        if (hasData && !allHidden) drawSeries(canvas)
        val top = topLabel ?: scale.label(scale.top).also { topLabel = it }
        drawText(canvas, pLabel, top, plot.left, panel.top + padY + strip / 2, Paint.Align.LEFT, cLabel)
        drawText(canvas, pLabel, "0", plot.left, panel.bottom - padY - strip / 2, Paint.Align.LEFT, cLabel)
        valid = hasData
        if (!valid) return
        resolveAnchor()
        if (!allHidden) drawOverlay(canvas)
    }

    private fun baseline(paint: Paint, yMid: Float): Float {
        paint.getFontMetrics(metrics)
        return yMid - (metrics.ascent + metrics.descent) / 2
    }

    private fun drawText(canvas: Canvas, paint: Paint, text: String, x: Float, yMid: Float, align: Paint.Align, color: Int) {
        paint.color = color
        paint.textAlign = align
        canvas.drawText(text, x, baseline(paint, yMid), paint)
    }

    private fun drawHaloText(canvas: Canvas, paint: Paint, text: String, x: Float, yMid: Float, align: Paint.Align, color: Int) {
        halo.color = haloBg
        halo.textSize = paint.textSize
        halo.typeface = paint.typeface
        halo.textAlign = align
        canvas.drawText(text, x, baseline(paint, yMid), halo)
        drawText(canvas, paint, text, x, yMid, align, color)
    }

    private fun drawDot(canvas: Canvas, x: Float, y: Float, r: Float, color: Int) {
        fill.shader = null
        fill.color = haloBg
        canvas.drawCircle(x, y, r + dp(2f), fill)
        fill.color = color
        canvas.drawCircle(x, y, r, fill)
    }

    private fun drawBeacon(
        canvas: Canvas,
        x: Float,
        y: Float,
        coreR: Float,
        cutoutR: Float,
        haloR: Float,
        color: Int,
        haloAlpha: Int,
    ) {
        fill.shader = null
        fill.color = withAlpha(color, haloAlpha)
        canvas.drawCircle(x, y, haloR, fill)
        fill.color = haloBg
        canvas.drawCircle(x, y, cutoutR, fill)
        fill.color = color
        canvas.drawCircle(x, y, coreR, fill)
    }

    private fun drawRingDot(canvas: Canvas, x: Float, y: Float, r: Float, color: Int) {
        fill.shader = null
        fill.color = haloBg
        canvas.drawCircle(x, y, r + dp(0.9f), fill)
        ringStroke.color = color
        canvas.drawCircle(x, y, r, ringStroke)
    }

    private fun drawGrid(canvas: Canvas, scale: Scale) {
        for (i in 0 until MAX_GRID_LINES) {
            if (i > 0 && !(scale.step > 0)) break
            val g = i * scale.step
            val yy = yOf(g)
            if (yy < plot.top - 0.5f) break
            val y = yy.roundToInt().toFloat()
            if (i == 0) {
                flat.color = cAxis
                canvas.drawRect(plot.left, y, plot.right, y + hairline, flat)
            } else {
                canvas.drawLine(plot.left, y, plot.right, y, gridStroke)
            }
            val label = gridLabels[i] ?: scale.label(g).also { gridLabels[i] = it }
            val available = (plot.left - paddingLeft - dp(8f)).coerceAtLeast(1f)
            pSmall.textScaleX = min(1f, available / pSmall.measureText(label).coerceAtLeast(1f))
            drawText(canvas, pSmall, label, plot.left - dp(6f), y, Paint.Align.RIGHT, cMuted)
            pSmall.textScaleX = 1f
        }
    }

    /** The axis' scale for [peak], kept with its labels while the peak holds. */
    private fun scaleFor(peak: Double): Scale {
        lastScale?.let { if (scaleAxis === axis && scalePeak == peak) return it }
        val scale = axis.scale(peak)
        lastScale = scale
        scaleAxis = axis
        scalePeak = peak
        gridLabels.fill(null)
        topLabel = null
        return scale
    }

    /** From each stop to the next start; while the core is stopped, the last one runs to the window's end. */
    private fun drawBands(canvas: Canvas) {
        var openAt = -1L
        for (m in 0 until markers.size) {
            val marker = markers[m]
            if (marker.kind == LiveStatsBatch.MARKER_STOPPED) {
                if (openAt < 0L) openAt = marker.t
            } else if (openAt >= 0L) {
                drawBand(canvas, openAt, marker.t)
                openAt = -1L
            }
        }
        if (openAt >= 0L && !running) drawBand(canvas, openAt, viewEnd)
    }

    private fun drawBand(canvas: Canvas, from: Long, to: Long) {
        val x0 = max(plot.left, xOf(from))
        val x1 = min(plot.right, xOf(to))
        if (x1 <= x0) return
        flat.color = cStopped
        canvas.drawRect(x0, plot.top, x1, plot.bottom, flat)
        canvas.save()
        canvas.clipRect(x0, plot.top, x1, plot.bottom)
        line.pathEffect = null
        line.strokeWidth = dp(0.8f)
        line.color = cHatch
        val step = dp(8f)
        val h = plot.height()
        var x = floor((x0 - h) / step) * step
        while (x < x1) {
            canvas.drawLine(x, plot.bottom, x + h, plot.top, line)
            x += step
        }
        canvas.restore()
        if (x1 - x0 > stoppedWidth + dp(20f)) {
            val bw = stoppedWidth + dp(14f)
            val bh = max(dp(20f), textHeight(pSmallMedium) + dp(6f))
            val cx = (x0 + x1) / 2f
            val cy = plot.centerY()
            rect.set(cx - bw / 2f, cy - bh / 2f, cx + bw / 2f, cy + bh / 2f)
            fill.shader = null
            fill.color = withAlpha(surface, 236)
            canvas.drawRoundRect(rect, dp(6f), dp(6f), fill)
            border.color = panelLine
            canvas.drawRoundRect(rect, dp(6f), dp(6f), border)
            drawText(canvas, pSmallMedium, stoppedText, cx, cy, Paint.Align.CENTER, cInk2)
        }
    }

    private var lane0Count = 0
    private var lane1Count = 0
    private val lane0Left = FloatArray(128)
    private val lane0Right = FloatArray(128)
    private val lane1Left = FloatArray(128)
    private val lane1Right = FloatArray(128)

    private fun fitsInLane(leftArr: FloatArray, rightArr: FloatArray, count: Int, l: Float, r: Float): Boolean {
        if (count >= leftArr.size) return false
        for (i in 0 until count) {
            if (l < rightArr[i] && r > leftArr[i]) return false
        }
        return true
    }

    private fun accentOf(kind: Int): Int = when (kind) {
        LiveStatsBatch.MARKER_STARTED -> cEventStart
        LiveStatsBatch.MARKER_SWITCHED -> cEventSwitch
        else -> cEventStop
    }

    private fun glyphOf(kind: Int): String = when (kind) {
        LiveStatsBatch.MARKER_STARTED -> "▶"
        LiveStatsBatch.MARKER_SWITCHED -> "⇄"
        else -> "■"
    }

    private fun wrapMarkerText(text: String, paint: Paint, maxWidth: Float): List<String> {
        if (text.isEmpty() || paint.measureText(text) <= maxWidth) return listOf(text)
        val arrowIdx = text.indexOf(" → ")
        if (arrowIdx > 0) {
            val from = text.substring(0, arrowIdx)
            val to = "→ " + text.substring(arrowIdx + 3)
            return wrap(from, paint, maxWidth) + wrap(to, paint, maxWidth)
        }
        return wrap(text, paint, maxWidth)
    }

    private fun layoutMarkers() {
        markerCount = 0
        for (m in 0 until markers.size) {
            val marker = markers[m]
            if (marker.t < viewStart || marker.t > viewEnd) continue
            val x = xOf(marker.t)
            val text = flagText(marker)
            if (markerCount == markerItems.size) markerItems.add(MarkerItem())
            val item = markerItems[markerCount++]
            item.kind = marker.kind
            item.x = x.roundToInt().toFloat()
            item.text = text
            item.lines = emptyList()
            item.hasFlag = false
        }

        placedFlags.clear()
        val gap = dp(4f)
        val chromeW = dp(26f)
        val padY = dp(4f)
        val minLeft = plot.left + dp(2f)
        val maxRight = plot.right - dp(2f)
        val maxFlagW = max(dp(96f), maxRight - minLeft)
        val maxTextW = (maxFlagW - chromeW).coerceAtLeast(dp(48f))

        // Prioritize newest events first so rapid switches never get hidden by older labels.
        for (k in markerCount - 1 downTo 0) {
            val item = markerItems[k]
            val lines = wrapMarkerText(item.text, pFlag, maxTextW)
            var textW = 0f
            for (l in lines) textW = max(textW, pFlag.measureText(l))
            val w = min(maxFlagW, ceil(textW) + chromeW)
            val h = lines.size * flagLineH + padY * 2

            var fx = item.x + dp(5f)
            if (fx + w > maxRight) fx = item.x - dp(5f) - w
            fx = fx.coerceIn(minLeft, max(minLeft, maxRight - w))

            var yTop = plot.top + dp(3f)
            var adjusted = true
            while (adjusted) {
                adjusted = false
                for (p in placedFlags) {
                    val overlaps = fx - gap < p.right &&
                        fx + w + gap > p.left &&
                        yTop - gap < p.bottom &&
                        yTop + h + gap > p.top
                    if (overlaps) {
                        yTop = p.bottom + gap
                        adjusted = true
                    }
                }
            }
            if (yTop + h <= plot.bottom - dp(8f)) {
                item.lines = lines
                item.hasFlag = true
                item.flag.set(fx, yTop, fx + w, yTop + h)
                placedFlags.add(item.flag)
            }
        }
    }

    /** [markerText] of a flag, kept: the flags are laid out every frame. */
    private fun flagText(marker: Marker): String {
        val cache = when (marker.kind) {
            LiveStatsBatch.MARKER_STARTED -> startedFlags
            LiveStatsBatch.MARKER_SWITCHED -> switchedFlags
            else -> return stoppedFlag ?: markerText(marker, false).also { stoppedFlag = it }
        }
        cache[marker.text]?.let { return it }
        if (cache.size >= 64) cache.clear()
        return markerText(marker, false).also { cache[marker.text] = it }
    }

    private fun drawFlags(canvas: Canvas) {
        val padY = dp(4f)
        for (k in 0 until markerCount) {
            val item = markerItems[k]
            if (!item.hasFlag) continue
            val flag = item.flag
            val accent = accentOf(item.kind)
            val glyph = glyphOf(item.kind)

            fill.shader = null
            fill.color = withAlpha(surface, 248)
            canvas.drawRoundRect(flag, dp(7f), dp(7f), fill)
            border.color = withAlpha(accent, 84)
            canvas.drawRoundRect(flag, dp(7f), dp(7f), border)

            fill.color = accent
            rect.set(flag.left + dp(3.5f), flag.top + dp(4f), flag.left + dp(6f), flag.bottom - dp(4f))
            canvas.drawRoundRect(rect, dp(2f), dp(2f), fill)

            if (item.x < flag.left || item.x > flag.right) {
                val ay = flag.centerY().coerceIn(plot.top, plot.bottom)
                drawDot(canvas, item.x, ay, dp(2.2f), accent)
            } else {
                drawDot(canvas, item.x, plot.top, dp(2.2f), accent)
            }

            val firstLineCy = flag.top + padY + flagLineH / 2f
            drawText(canvas, pFlag, glyph, flag.left + dp(13f), firstLineCy, Paint.Align.CENTER, accent)
            var ly = firstLineCy
            val textX = flag.left + dp(20f)
            for (lineText in item.lines) {
                drawText(canvas, pFlag, lineText, textX, ly, Paint.Align.LEFT, ink)
                ly += flagLineH
            }
        }
    }

    private fun markerText(marker: Marker, note: Boolean): String = when (marker.kind) {
        LiveStatsBatch.MARKER_STARTED ->
            if (note) context.getString(R.string.live_graph_started, marker.text) else marker.text

        LiveStatsBatch.MARKER_SWITCHED -> {
            val parts = marker.text.split('\t', limit = 2)
            if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
                if (note) {
                    context.getString(R.string.live_graph_switched_from_to, parts[0], parts[1])
                } else {
                    "${parts[0]} → ${parts[1]}"
                }
            } else {
                if (note) context.getString(R.string.live_graph_switched, marker.text) else marker.text
            }
        }

        else -> stoppedText
    }

    private fun washShaderFor(color: Int): LinearGradient {
        if (washShaderTop != plot.top || washShaderBottom != plot.bottom || washShaderCompact != compact) {
            washShaders.clear()
            washShaderTop = plot.top
            washShaderBottom = plot.bottom
            washShaderCompact = compact
        }
        return washShaders.getOrPut(color) {
            val colors = if (compact) {
                intArrayOf(withAlpha(color, 62), withAlpha(color, 26), withAlpha(color, 3))
            } else {
                intArrayOf(withAlpha(color, 58), withAlpha(color, 24), withAlpha(color, 2))
            }
            LinearGradient(
                0f,
                plot.top,
                0f,
                plot.bottom,
                colors,
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
    }

    private fun drawSeries(canvas: Canvas) {
        if (nb == 0) return
        canvas.save()
        if (compact) {
            panelClipPath.reset()
            panelClipPath.addRoundRect(panel, dp(12f), dp(12f), Path.Direction.CW)
            canvas.clipPath(panelClipPath)
        } else {
            canvas.clipRect(plot.left, plot.top - dp(8f), plot.right + dp(9f), plot.bottom + dp(2f))
        }
        for (j in drawOrder) {
            if (!seriesOn[j]) continue
            val row = rows[seriesRow[j]]
            val column = columns[seriesColumn[j]]
            val dashed = !compact && column.dashed
            val wash = row.wash && column.wash
            val glow = compact || (!dashed && wash)
            line.strokeWidth = dp(
                when {
                    compact -> 1.9f
                    dashed -> 1.5f
                    wash -> 2.2f
                    else -> 1.85f
                }
            )
            line.color = when {
                compact -> row.color
                dashed -> withAlpha(row.color, 175)
                wash -> row.color
                else -> withAlpha(row.color, 225)
            }
            line.pathEffect = if (dashed) dashUp else null
            var start = -1
            for (i in 0..nb) {
                val ok = i < nb && !valueAt(i, j).isNaN()
                if (start >= 0 && (!ok || bucketBrk[i])) {
                    drawRun(canvas, j, start, i - 1, wash, glow, row.color)
                    start = -1
                }
                if (ok && start < 0) start = i
            }
        }
        line.pathEffect = null
        fill.shader = null
        canvas.restore()

        if (compact) {
            canvas.save()
            canvas.clipPath(panelClipPath)
        }
        for (j in drawOrder) {
            if (!seriesOn[j]) continue
            val last = valueAt(nb - 1, j)
            if (last.isNaN()) continue
            val row = rows[seriesRow[j]]
            val dashed = !compact && columns[seriesColumn[j]].dashed
            val ex = bucketX[nb - 1]
            val ey = yOf(last.toDouble())
            when {
                compact -> drawBeacon(canvas, ex, ey, dp(2.3f), dp(3.4f), dp(5.4f), row.color, 44)
                dashed -> drawRingDot(canvas, ex, ey, dp(3.1f), row.color)
                else -> drawBeacon(canvas, ex, ey, dp(3.3f), dp(5f), dp(7.5f), row.color, 38)
            }
        }
        if (compact) {
            canvas.restore()
        }
    }

    private fun drawRun(canvas: Canvas, j: Int, a: Int, b: Int, wash: Boolean, glow: Boolean, color: Int) {
        if (a == b) {
            fill.shader = null
            fill.color = color
            canvas.drawCircle(bucketX[a], yOf(valueAt(a, j).toDouble()), dp(1.8f), fill)
            return
        }
        val n = b - a + 1
        for (k in 0 until n) {
            xs[k] = bucketX[a + k]
            ys[k] = yOf(valueAt(a + k, j).toDouble())
        }
        trace(linePath, n)
        if (wash) {
            fillPath.set(linePath)
            fillPath.lineTo(xs[n - 1], plot.bottom)
            fillPath.lineTo(xs[0], plot.bottom)
            fillPath.close()
            fill.shader = washShaderFor(color)
            canvas.drawPath(fillPath, fill)
            fill.shader = null
        }
        if (glow) {
            glowLine.strokeWidth = dp(if (compact) 4.5f else 5f)
            glowLine.color = withAlpha(color, if (compact) 34 else 26)
            canvas.drawPath(linePath, glowLine)
        }
        canvas.drawPath(linePath, line)
    }

    // Fritsch–Carlson monotone cubic: clamped tangents never overshoot a point, so the curve stays within each pair's range.
    private fun trace(path: Path, n: Int) {
        path.reset()
        path.moveTo(xs[0], ys[0])
        if (n < 3 || !smooth) {
            for (i in 1 until n) path.lineTo(xs[i], ys[i])
            return
        }
        for (i in 0 until n - 1) {
            val dx = xs[i + 1] - xs[i]
            slopes[i] = (ys[i + 1] - ys[i]) / (if (dx != 0f) dx else 1f)
        }
        tangents[0] = slopes[0]
        tangents[n - 1] = slopes[n - 2]
        for (i in 1 until n - 1) {
            tangents[i] = if (slopes[i - 1] * slopes[i] <= 0f) 0f else (slopes[i - 1] + slopes[i]) / 2
        }
        for (i in 0 until n - 1) {
            if (slopes[i] == 0f) {
                tangents[i] = 0f
                tangents[i + 1] = 0f
                continue
            }
            val a = tangents[i] / slopes[i]
            val b = tangents[i + 1] / slopes[i]
            val s = a * a + b * b
            if (s > 9f) {
                val t = 3f / sqrt(s)
                tangents[i] = t * a * slopes[i]
                tangents[i + 1] = t * b * slopes[i]
            }
        }
        for (i in 0 until n - 1) {
            val h = (xs[i + 1] - xs[i]) / 3
            path.cubicTo(xs[i] + h, ys[i] + tangents[i] * h, xs[i + 1] - h, ys[i + 1] - tangents[i + 1] * h, xs[i + 1], ys[i + 1])
        }
    }

    /** Ticks on round local clock times; labels that would collide with each other or the time pill are left out. */
    private fun drawTimeAxis(canvas: Canvas, crossX: Float) {
        axisCount = 0
        val tick = max(1000L, tickMs)
        val wallStart = viewStart + wallOffset
        val wallEnd = viewEnd + wallOffset
        val tz = TimeZone.getDefault().getOffset(wallEnd).toLong()
        val seconds = tick < 60_000L
        var tw = -(-(wallStart + tz)).floorDiv(tick) * tick - tz
        while (tw <= wallEnd) {
            val x = xOf(tw - wallOffset)
            if (x >= plot.left - 0.5f) {
                if (axisCount == axisLabels.size) axisLabels.add(AxisLabel())
                val label = axisLabels[axisCount++]
                if (label.wall != tw || label.seconds != seconds) {
                    label.wall = tw
                    label.seconds = seconds
                    label.text = clock(tw, seconds)
                    label.width = pSmall.measureText(label.text)
                }
                label.x = x
            }
            tw += tick
        }
        val y = plot.bottom.roundToInt().toFloat()
        flat.color = cAxis
        for (k in 0 until axisCount) {
            val x = axisLabels[k].x.roundToInt().toFloat()
            canvas.drawRect(x, y, x + hairline, y + dp(4f), flat)
        }
        val labelY = plot.bottom + dp(4f) + pillH / 2
        var lastRight = Float.NEGATIVE_INFINITY
        for (k in 0 until axisCount) {
            val label = axisLabels[k]
            val half = label.width / 2
            if (label.x - half < paddingLeft + dp(2f) || label.x + half > plot.right + dp(6f) || label.x - half < lastRight + dp(14f)) continue
            if (!crossX.isNaN() && abs(label.x - crossX) < half + dp(40f)) continue
            drawText(canvas, pSmall, label.text, label.x, labelY, Paint.Align.CENTER, cMuted)
            lastRight = label.x + half
        }
    }

    private fun drawMessage(canvas: Canvas, title: String, body: String) {
        val availW = (width - paddingLeft - paddingRight).toFloat()
        val lines = wrap(body, pBase, max(dp(120f), availW - dp(40f)))
        val cx = paddingLeft + availW / 2f
        val gap = dp(6f)
        val totalH = messageTitleH + gap + lines.size * messageLineH
        var y = paddingTop + (height - paddingTop - paddingBottom - totalH) / 2f + messageTitleH * 0.5f
        drawText(canvas, pTitle, title, cx, y, Paint.Align.CENTER, ink)
        y += messageTitleH * 0.5f + gap + messageLineH * 0.45f
        for (text in lines) {
            drawText(canvas, pBase, text, cx, y, Paint.Align.CENTER, cMuted)
            y += messageLineH
        }
    }

    private fun wrap(text: String, paint: Paint, maxWidth: Float): List<String> {
        val out = ArrayList<String>()
        var start = 0
        while (start < text.length) {
            var end = start + max(1, paint.breakText(text, start, text.length, true, maxWidth, null))
            if (end < text.length) {
                val space = text.lastIndexOf(' ', end)
                if (space > start) end = space
            }
            out.add(text.substring(start, end).trim())
            start = end
            while (start < text.length && text[start] == ' ') start++
        }
        return out
    }

    // ------------------------------------------------------------------------------------------------ crosshair

    private fun drawOverlay(canvas: Canvas) {
        if (!valid || ap < 0 || apSeries < 0) return
        val focus = apSeries
        val focusValue = valueAt(ap, focus).toDouble()
        val bx = bucketX[ap]
        val cx = bx.roundToInt().toFloat()
        val cy = yOf(focusValue)
        val hy = cy.coerceIn(plot.top, plot.bottom).roundToInt().toFloat()
        canvas.drawLine(cx + 0.5f, plot.top, cx + 0.5f, plot.bottom, crosshairV)
        canvas.drawLine(plot.left, hy + 0.5f, plot.right, hy + 0.5f, crosshairH)
        val other = dp(if (compact) 2.5f else 3f)
        for (j in 0 until ns) {
            if (!seriesOn[j] || j == focus) continue
            val v = valueAt(ap, j)
            if (!v.isNaN()) drawDot(canvas, bx, yOf(v.toDouble()), other, rows[seriesRow[j]].color)
        }
        val focusColor = rows[seriesRow[focus]].color
        if (compact) {
            drawBeacon(canvas, bx, cy, dp(3.1f), dp(4.5f), dp(6.8f), focusColor, 48)
        } else {
            drawBeacon(canvas, bx, cy, dp(4.2f), dp(6.2f), dp(9f), focusColor, 44)
        }
        if (!compact) {
            drawPill(canvas, clock(bucketTo[ap] + wallOffset, true), cx + 0.5f, plot.bottom + dp(3f), centered = true)
            drawPill(canvas, axis.format(focusValue), plot.left - dp(4f), hy, centered = false, alignRight = true)
        }
        drawCard(canvas, cx + 0.5f, cy, focus)
    }

    private fun drawPill(canvas: Canvas, text: String, x: Float, y: Float, centered: Boolean, alignRight: Boolean = false) {
        val rawTextW = pSmallBold.measureText(text)
        val padX = dp(6f)
        val minBound = paddingLeft + dp(2f)
        val maxBound = width - paddingRight - dp(2f)
        if (alignRight) {
            val maxW = (x - minBound).coerceAtLeast(padX * 2 + dp(8f))
            val maxTextW = (maxW - padX * 2).coerceAtLeast(1f)
            val scaleX = min(1f, maxTextW / rawTextW.coerceAtLeast(1f))
            val w = ceil(rawTextW * scaleX) + padX * 2
            val left = (x - w).coerceAtLeast(minBound)
            val pillTop = y - pillH / 2
            rect.set(left, pillTop, left + w, pillTop + pillH)
            fill.shader = null
            fill.color = ink
            canvas.drawRoundRect(rect, dp(6f), dp(6f), fill)
            pSmallBold.textScaleX = scaleX
            drawText(canvas, pSmallBold, text, rect.centerX(), rect.centerY(), Paint.Align.CENTER, surface)
            pSmallBold.textScaleX = 1f
            return
        }
        val w = ceil(rawTextW) + padX * 2
        val left = (if (centered) x - w / 2 else x).coerceIn(minBound, max(minBound, maxBound - w))
        val pillTop = if (centered) y else y - pillH / 2
        rect.set(left, pillTop, left + w, pillTop + pillH)
        fill.shader = null
        fill.color = ink
        canvas.drawRoundRect(rect, dp(6f), dp(6f), fill)
        drawText(canvas, pSmallBold, text, rect.centerX(), rect.centerY(), Paint.Align.CENTER, surface)
    }

    private fun drawCard(canvas: Canvas, cx: Float, anchorY: Float, focus: Int) {
        val nc = columns.size
        val multi = nc > 1
        val font = if (compact) pSmall else pBase
        val valueFont = if (compact) pSmallBold else pBold
        val subFont = if (compact) pLabel else pSmall
        val rowH = if (compact) compactRowH else cardRowH
        val padX = dp(if (compact) 8f else 10f)
        val headH = rowH + dp(2f)

        cardColumns.clear()
        for (c in 0 until nc) if (columns[c].key !in hiddenColumns) cardColumns.add(c)
        val n = bucketN[ap]
        val to = clock(bucketTo[ap] + wallOffset, true)
        val head = if (n > 1) clock(bucketFrom[ap] + wallOffset, true) + " – " + to else to
        val sub = if (n > 1) context.getString(R.string.live_graph_peak, (n * pointIntervalMs / 1000.0).roundToInt()) else ""

        cardLines.clear()
        cardValues.clear()
        var rowCount = 0
        for (r in rows.indices) {
            if (rows[r].key in hiddenRows) continue
            if (cardColumns.none { !valueAt(ap, r * nc + it).isNaN() }) continue
            val offset = cardValues.size
            for (c in cardColumns) {
                val v = valueAt(ap, r * nc + c)
                cardValues.add(if (v.isNaN()) "—" else axis.format(v.toDouble()))
            }
            cardLines.add(CardLine(CARD_ROW, r, seriesRow[focus] == r, "", offset))
            rowCount++
        }
        if (!compact && rowCount > 1) {
            val offset = cardValues.size
            for (c in cardColumns) {
                val v = bucketTotal[ap * nc + c]
                cardValues.add(axis.format(if (v.isNaN()) 0.0 else v.toDouble()))
            }
            cardLines.add(CardLine(CARD_TOTAL, -1, false, totalText, offset))
        }
        val minX = if (compact) dp(2f) else plot.left + dp(4f)
        val maxX = if (compact) width - dp(4f) else width - paddingRight - dp(4f)
        val maxCardW = max(dp(160f), maxX - minX)
        val noteIndent = dp(13f)
        val maxNoteTextW = max(dp(64f), maxCardW - padX * 2 - noteIndent)

        var hasNotes = false
        if (withEvents) {
            val reach = kms / 2 + pointIntervalMs / 2
            val tx = bucketTx[ap]
            for (marker in markers) {
                if (abs(marker.t - tx) <= reach) {
                    val wrapped = wrapMarkerText(markerText(marker, true), subFont, maxNoteTextW)
                    for (idx in wrapped.indices) {
                        cardLines.add(
                            CardLine(
                                kind = CARD_NOTE,
                                row = -1,
                                focus = false,
                                text = wrapped[idx],
                                values = -1,
                                markerKind = marker.kind,
                                noteFirst = idx == 0,
                            )
                        )
                    }
                    hasNotes = true
                }
            }
        }

        var nameW = font.measureText(totalText)
        var noteW = 0f
        var dataLinesH = 0f
        var noteLinesH = 0f
        for (cardLine in cardLines) {
            if (cardLine.kind == CARD_NOTE) {
                noteW = max(noteW, noteIndent + subFont.measureText(cardLine.text))
                noteLinesH += noteRowH
            } else {
                if (cardLine.kind == CARD_ROW) {
                    nameW = max(nameW, font.measureText(rowNames[cardLine.row]))
                }
                dataLinesH += rowH
            }
        }
        val vc = cardColumns.size
        val rights = FloatArray(vc)
        var colsTotal = 0f
        for (k in 0 until vc) {
            var w = if (multi) valueFont.measureText(columns[cardColumns[k]].arrow) else 0f
            for (cardLine in cardLines) {
                if (cardLine.values >= 0) w = max(w, valueFont.measureText(cardValues[cardLine.values + k]))
            }
            rights[k] = w
            colsTotal += dp(14f) + w
        }
        val headW = valueFont.measureText(head)
        val subW = if (sub.isEmpty()) 0f else dp(8f) + subFont.measureText(sub)
        val w = min(
            maxCardW,
            ceil(maxOf(dp(14f) + nameW + colsTotal, noteW, headW + subW + dp(16f) + if (multi) colsTotal else 0f)) + padX * 2,
        )
        val noteGap = if (hasNotes && dataLinesH > 0f) dp(6f) else 0f
        val h = dp(8f) + headH + dp(6f) + dataLinesH + noteGap + noteLinesH + dp(6f)
        var x = cx + dp(16f)
        if (x + w > maxX) x = cx - dp(16f) - w
        x = max(minX, x)
        val lo = if (compact) dp(2f) else max(paddingTop + dp(4f), plot.top)
        val hi = max(lo, if (compact) height - h - dp(2f) else min(height - paddingBottom - h - dp(4f), plot.bottom - h))
        val y = (anchorY - h / 2).coerceIn(lo, hi)
        var acc = x + padX + dp(14f) + nameW
        for (k in 0 until vc) {
            acc += dp(14f) + rights[k]
            rights[k] = acc
        }

        rect.set(x, y, x + w, y + h)
        fill.shader = null
        fill.color = surface
        canvas.drawRoundRect(rect, dp(10f), dp(10f), fill)
        border.color = cBorder
        canvas.drawRoundRect(rect, dp(10f), dp(10f), border)
        var ly = y + dp(8f) + headH / 2
        drawText(canvas, valueFont, head, x + padX, ly, Paint.Align.LEFT, ink)
        if (sub.isNotEmpty()) drawText(canvas, subFont, sub, x + padX + headW + dp(8f), ly, Paint.Align.LEFT, cMuted)
        if (multi) {
            for (k in 0 until vc) drawText(canvas, valueFont, columns[cardColumns[k]].arrow, rights[k], ly, Paint.Align.RIGHT, cMuted)
        }
        val separator = (y + dp(8f) + headH + dp(2f)).roundToInt().toFloat()
        flat.color = cGrid
        canvas.drawRect(x + 1, separator, x + w - 1, separator + hairline, flat)
        var curY = separator + dp(4f)
        var drewNoteSep = false
        for (cardLine in cardLines) {
            val lx = x + padX
            when (cardLine.kind) {
                CARD_ROW -> {
                    ly = curY + rowH / 2f
                    val row = rows[cardLine.row]
                    if (cardLine.focus) {
                        fill.shader = null
                        fill.color = cFocus
                        rect.set(x + dp(4f), ly - rowH / 2, x + w - dp(4f), ly + rowH / 2)
                        canvas.drawRoundRect(rect, dp(5f), dp(5f), fill)
                    }
                    fill.shader = null
                    fill.color = row.color
                    canvas.drawCircle(lx + dp(4f), ly, dp(3.5f), fill)
                    drawText(canvas, font, rowNames[cardLine.row], lx + dp(14f), ly, Paint.Align.LEFT, ink)
                    curY += rowH
                }

                CARD_TOTAL -> {
                    ly = curY + rowH / 2f
                    drawText(canvas, font, totalText, lx + dp(14f), ly, Paint.Align.LEFT, cInk2)
                    curY += rowH
                }

                else -> {
                    if (!drewNoteSep && dataLinesH > 0f) {
                        val nSep = (curY + dp(2.5f)).roundToInt().toFloat()
                        flat.color = cGrid
                        canvas.drawRect(x + padX, nSep, x + w - padX, nSep + hairline, flat)
                        curY += dp(6f)
                        drewNoteSep = true
                    }
                    ly = curY + noteRowH / 2f
                    if (cardLine.noteFirst) {
                        drawText(canvas, subFont, glyphOf(cardLine.markerKind), lx + dp(4f), ly, Paint.Align.CENTER, accentOf(cardLine.markerKind))
                    }
                    drawText(canvas, subFont, cardLine.text, lx + noteIndent, ly, Paint.Align.LEFT, ink)
                    curY += noteRowH
                }
            }
            if (cardLine.values >= 0) {
                for (k in 0 until vc) {
                    drawText(canvas, valueFont, cardValues[cardLine.values + k], rights[k], ly, Paint.Align.RIGHT, ink)
                }
            }
        }
    }

    private fun nearestByX(x: Float): Int {
        var lo = 0
        var hi = nb - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (bucketX[mid] < x) lo = mid + 1 else hi = mid
        }
        if (lo > 0 && abs(bucketX[lo - 1] - x) <= abs(bucketX[lo] - x)) lo--
        return lo
    }

    private fun nearestByTime(t: Long): Int {
        var lo = 0
        var hi = nb - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (bucketTx[mid] < t) lo = mid + 1 else hi = mid
        }
        if (lo > 0 && abs(bucketTx[lo - 1] - t) <= abs(bucketTx[lo] - t)) lo--
        return lo
    }

    private fun pickSeries(bucket: Int, y: Float): Int {
        var best = -1
        var bestDistance = Float.POSITIVE_INFINITY
        for (j in 0 until ns) {
            if (!seriesOn[j]) continue
            val v = valueAt(bucket, j)
            if (v.isNaN()) continue
            val distance = abs(yOf(v.toDouble()) - y)
            if (distance < bestDistance) {
                bestDistance = distance
                best = j
            }
        }
        return best
    }

    /** The crosshair stays on its moment as the window moves, and on its line while that has a value there. */
    private fun resolveAnchor(fromDraw: Boolean = true) {
        ap = -1
        apSeries = -1
        if (!anchorSet || nb == 0) return
        val index = nearestByTime(anchorT)
        if (abs(bucketTx[index] - anchorT) > kms || bucketX[index] < plot.left) {
            anchorSet = false
            if (fromDraw) {
                post { if (!anchorSet) onScrubChanged?.invoke(false, 0L) }
            }
            return
        }
        val nc = columns.size
        var j = if (anchorRow in rows.indices && anchorColumn in 0 until nc) anchorRow * nc + anchorColumn else -1
        if (j < 0 || !seriesOn[j] || valueAt(index, j).isNaN()) {
            j = pickSeries(index, plot.centerY())
            if (j < 0) return
            anchorRow = seriesRow[j]
            anchorColumn = seriesColumn[j]
        }
        apSeries = j
        ap = index
    }

    private fun pointAt(x: Float, y: Float) {
        if (!valid || nb == 0 || allHidden) return
        val bucket = nearestByX(x.coerceIn(plot.left, plot.right))
        if (bucketX[bucket] < plot.left) return
        val j = pickSeries(bucket, y)
        if (j < 0) return
        anchorSet = true
        anchorT = bucketTx[bucket]
        anchorRow = seriesRow[j]
        anchorColumn = seriesColumn[j]
        ap = bucket
        apSeries = j
        invalidate()
        onScrubChanged?.invoke(true, anchorT)
    }

    /** A tap shows the crosshair at that moment and the next tap hides it; a horizontal drag scrubs. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!valid || nb == 0 || allHidden) return false
                downX = event.x
                downY = event.y
                scrubbing = false
                hadAnchor = anchorSet
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = abs(event.x - downX)
                if (!scrubbing && dx > touchSlop && dx > abs(event.y - downY)) {
                    scrubbing = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (scrubbing) pointAt(event.x, event.y)
            }

            MotionEvent.ACTION_UP -> {
                if (!scrubbing) {
                    if (hadAnchor) {
                        anchorSet = false
                        ap = -1
                        apSeries = -1
                        invalidate()
                        onScrubChanged?.invoke(false, 0L)
                    } else {
                        pointAt(event.x, event.y)
                    }
                    performClick()
                }
                scrubbing = false
            }

            MotionEvent.ACTION_CANCEL -> scrubbing = false
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()
}

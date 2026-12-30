package io.nekohasekai.sagernet.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import androidx.core.graphics.ColorUtils
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class WallpaperStyle(
    val enabled: Boolean = false,
    val fade: Int = 16,
    val blur: Int = 2,
    val opacity: Int = 46,
    val zoom: Float = 1f,
    val x: Float = .5f,
    val y: Float = .5f,
    val aspect: Float = 0f,
) {
    fun cardColor(color: Int) = ColorUtils.setAlphaComponent(color, opacity.coerceIn(0, 100) * 255 / 100)

    fun frostAlpha(): Int {
        val clamped = opacity.coerceIn(0, 100)
        if (clamped == 0 || clamped == 100 || fade.coerceIn(0, 100) == 100) return 0
        return if (clamped >= 30) 220 else (220 * clamped + 15) / 30
    }

    fun centered() = copy(zoom = 1f, x = .5f, y = .5f, aspect = 0f)

    fun selection(w: Int, h: Int): WallpaperSelection {
        require(w > 0 && h > 0)
        if (aspect <= 0f) return WallpaperSelection(0, 0, w, h)
        val width = (min(w.toFloat(), h * aspect) / zoom).roundToInt().coerceIn(1, w)
        val height = (min(h.toFloat(), w / aspect) / zoom).roundToInt().coerceIn(1, h)
        return WallpaperSelection(((w - width) * x).roundToInt().coerceIn(0, w - width),
            ((h - height) * y).roundToInt().coerceIn(0, h - height), width, height)
    }

    fun selectedImage(image: Bitmap): Bitmap {
        val region = selection(image.width, image.height)
        return Bitmap.createBitmap(image, region.left, region.top, region.width, region.height)
    }

    // x and y are fractions of the overflow. They stay valid when the window rotates.
    fun crop(w: Int, h: Int, imageW: Int, imageH: Int): WallpaperCrop {
        val scale = max(w.toFloat() / imageW, h.toFloat() / imageH) * zoom
        return WallpaperCrop(scale, (imageW * scale - w).coerceAtLeast(0f), (imageH * scale - h).coerceAtLeast(0f))
    }
}

internal data class WallpaperSelection(val left: Int, val top: Int, val width: Int, val height: Int)

// Only correct strong backlighting under labels. Leave midtones and the rest of the photo alone.
internal class FrostContrast(opacity: Int, private val dark: Boolean) {
    private val tint = opacity.coerceIn(0, 99) / 100f
    private val floor = ((148f - tint * 245f) / (1f - tint)).coerceAtLeast(0f)
    private val ceiling = ((98f - tint * 30f) / (1f - tint)).coerceAtMost(255f)

    fun offset(brightness: Int): Int {
        val distance = if (dark) 255f - brightness else brightness.toFloat()
        val amount = if (dark) 255f - ceiling else floor
        val lift = (amount - distance * .8f).coerceAtLeast(0f).roundToInt()
        return if (dark) -lift else lift
    }
}

internal data class WallpaperCrop(val scale: Float, val overflowX: Float, val overflowY: Float) {
    fun move(style: WallpaperStyle, dx: Float, dy: Float): WallpaperStyle {
        fun pan(value: Float, distance: Float, overflow: Float) =
            if (overflow < 1f) .5f else (value + distance / overflow).coerceIn(0f, 1f)
        return style.copy(x = pan(style.x, dx, overflowX), y = pan(style.y, dy, overflowY))
    }

    // Keep the point beneath the fingers in place until an edge reaches the frame.
    fun zoomTo(style: WallpaperStyle, zoom: Float, focusX: Float, focusY: Float,
               width: Int, height: Int): WallpaperStyle {
        val target = zoom.coerceIn(1f, 4f)
        val factor = target / style.zoom
        fun position(value: Float, focus: Float, overflow: Float, size: Int): Float {
            val next = (size + overflow) * factor - size
            if (next < 1f) return .5f
            return (((value * overflow + focus) * factor - focus) / next).coerceIn(0f, 1f)
        }
        return style.copy(zoom = target, x = position(style.x, focusX, overflowX, width),
            y = position(style.y, focusY, overflowY, height))
    }
}

internal class WallpaperDrawable(
    private val image: Bitmap,
    private val base: Int,
    style: WallpaperStyle,
    private val baked: Boolean = false,
) : Drawable() {
    private val transform = Matrix()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val shade = if (baked) null else Paint()
    var style = style
        set(value) {
            field = value
            onBoundsChange(bounds)
            invalidateSelf()
        }

    override fun onBoundsChange(bounds: Rect) {
        if (bounds.isEmpty) return
        val crop = style.crop(bounds.width(), bounds.height(), image.width, image.height)
        transform.setScale(crop.scale, crop.scale)
        transform.postTranslate(bounds.left - crop.overflowX * style.x, bounds.top - crop.overflowY * style.y)
        // Keep toolbar icons readable even with a white sky or a very dark photograph.
        shade?.shader = wallpaperShade(base, style.fade, bounds.top, bounds.height())
    }

    override fun draw(canvas: Canvas) {
        if (image.hasAlpha()) canvas.drawColor(base)
        canvas.drawBitmap(image, transform, paint)
        if (shade != null) canvas.drawRect(bounds, shade)
    }

    override fun getOpacity() = PixelFormat.OPAQUE
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
}

private fun wallpaperShade(base: Int, fade: Int, top: Int, height: Int): Shader {
    val tint = ColorUtils.setAlphaComponent(base, fade * 255 / 100)
    return LinearGradient(0f, top.toFloat(), 0f, top + height * .22f,
        ColorUtils.blendARGB(tint, base, .83f), tint, Shader.TileMode.CLAMP)
}

// Combines frost alpha (a1) and card tint alpha (a2) via SRC_OVER: aOut = a2 + a1 * (1 - a2).
internal fun computeCombinedFrostAlpha(frostAlpha: Int, surfaceAlpha: Int): Int {
    val a1 = frostAlpha.coerceIn(0, 255) / 255f
    val a2 = surfaceAlpha.coerceIn(0, 255) / 255f
    return ((a2 + a1 * (1f - a2)) * 255f).roundToInt().coerceIn(0, 255)
}

// Bakes the semi-transparent card tint into the small frost pixel buffer in-place so
// ordinary RecyclerView rows skip a full-card translucent fill overdraw pass per frame.
internal fun bakeFrostTintPixels(pixels: IntArray, frostAlpha: Int, surfaceColor: Int): Int {
    val surfaceAlpha = (surfaceColor ushr 24) and 0xFF
    val combined = computeCombinedFrostAlpha(frostAlpha, surfaceAlpha)
    if (combined == 0 || surfaceAlpha == 0) return combined
    val a1 = frostAlpha.coerceIn(0, 255) / 255f
    val a2 = surfaceAlpha / 255f
    val aOut = combined / 255f
    val sr = ((surfaceColor ushr 16) and 0xFF) * a2
    val sg = ((surfaceColor ushr 8) and 0xFF) * a2
    val sb = (surfaceColor and 0xFF) * a2
    val frostWeight = a1 * (1f - a2)
    for (i in pixels.indices) {
        val p = pixels[i]
        val r = ((sr + ((p ushr 16) and 0xFF) * frostWeight) / aOut).roundToInt().coerceIn(0, 255)
        val g = ((sg + ((p ushr 8) and 0xFF) * frostWeight) / aOut).roundToInt().coerceIn(0, 255)
        val b = ((sb + (p and 0xFF) * frostWeight) / aOut).roundToInt().coerceIn(0, 255)
        pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
    return combined
}

// Only the editor touches the source. All visible rows share a small filtered copy.
internal object HomeWallpaper {
    private fun prefs(context: Context) = context.getSharedPreferences("home_wallpaper", Context.MODE_PRIVATE)
    private fun folder(context: Context) = File(context.noBackupFilesDir, "home_wallpaper")
    data class Render(
        val style: WallpaperStyle,
        val bitmap: Bitmap,
        val version: Int,
        val base: Int,
        val surface: Int,
        val frost: Bitmap?,
        val frostCompositeAlpha: Int,
    )

    @Volatile var version = 0
        private set

    @Volatile var cached: Render? = null
        private set
    @Volatile var disabled = false
        private set

    fun trim() { cached = null }

    fun read(context: Context): WallpaperStyle = with(prefs(context)) {
        WallpaperStyle(
            enabled = getBoolean("enabled", false),
            fade = getInt("fade", 16).coerceIn(0, 100),
            blur = getInt("blur", 2).coerceIn(0, 24),
            opacity = getInt("opacity", WallpaperStyle().opacity).coerceIn(0, 100),
            zoom = getFloat("zoom", 1f).coerceIn(1f, 4f),
            x = getFloat("x", .5f).coerceIn(0f, 1f),
            y = getFloat("y", .5f).coerceIn(0f, 1f),
            aspect = getFloat("aspect", 0f),
        )
    }

    @Synchronized
    fun loadSource(context: Context): Bitmap? {
        val id = prefs(context).getString("image", null) ?: return null
        return BitmapFactory.decodeFile(File(folder(context), id + "-original").path)
    }

    @Synchronized
    fun load(context: Context, base: Int, surface: Int = base): Render? {
        cached?.takeIf { it.base == base && it.surface == surface }?.let { return it }
        val style = read(context)
        disabled = !style.enabled
        if (disabled) return null
        val id = prefs(context).getString("image", null) ?: return null
        val suffix = when {
            style.aspect > 0f -> "-screen"
            style.blur == 0 -> "-original"
            else -> "-soft"
        }
        val bitmap = BitmapFactory.decodeFile(File(folder(context), id + suffix).path,
            BitmapFactory.Options().apply { inMutable = true }) ?: return null
        // Composite the scrim on the worker once. No full-screen blending pass on each scroll.
        val canvas = Canvas(bitmap)
        if (bitmap.hasAlpha()) {
            canvas.drawColor(base, android.graphics.PorterDuff.Mode.DST_OVER)
            bitmap.setHasAlpha(false)
        }
        canvas.drawPaint(Paint().apply { shader = wallpaperShade(base, style.fade, 0, bitmap.height) })
        val display = if (style.aspect > 0f) style.centered() else style
        val rawFrostAlpha = style.frostAlpha()
        val cardSurface = style.cardColor(surface)
        val frostCompositeAlpha: Int
        val frost: Bitmap?
        if (rawFrostAlpha == 0) {
            frost = null
            frostCompositeAlpha = 0
        } else {
            frostCompositeAlpha = computeCombinedFrostAlpha(rawFrostAlpha, Color.alpha(cardSurface))
            frost = soften(
                source = bitmap,
                amount = 18,
                frost = FrostContrast(style.opacity, ColorUtils.calculateLuminance(base) < .45),
                tintSurfaceColor = cardSurface,
                tintFrostAlpha = rawFrostAlpha,
            )
        }
        return Render(display, bitmap, version, base, surface, frost, frostCompositeAlpha).also { cached = it }
    }

    @Synchronized
    fun save(context: Context, original: Bitmap?, style: WallpaperStyle, replaced: Boolean, cropped: Bitmap? = null) {
        val prefs = prefs(context)
        val dir = folder(context)
        val previous = prefs.getString("image", null)
        val old = read(context)
        val id = when {
            original == null -> null
            !replaced && previous != null && style.blur == old.blur && style.aspect == old.aspect &&
                style.zoom == old.zoom && style.x == old.x && style.y == old.y -> previous
            else -> {
                dir.mkdirs()
                val next = UUID.randomUUID().toString()
                fun write(bitmap: Bitmap, suffix: String) {
                    File(dir, next + suffix).outputStream().buffered().use {
                        val format = if (bitmap.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                        check(bitmap.compress(format, 95, it))
                    }
                }
                try {
                    if (!replaced && previous != null) {
                        File(dir, previous + "-original").copyTo(File(dir, next + "-original"))
                    } else write(original, "-original")
                    if (style.aspect > 0f) {
                        write(soften(requireNotNull(cropped), style.blur), "-screen")
                    } else if (style.blur > 0) write(soften(original, style.blur), "-soft")
                } catch (error: Exception) {
                    dir.listFiles()?.filter { it.name.startsWith(next) }?.forEach { it.delete() }
                    throw error
                }
                next
            }
        }
        // Publish both files together. A cancelled picker or failed write leaves the old pair intact.
        check(prefs.edit().putString("image", id).putBoolean("enabled", style.enabled && id != null)
            .putInt("fade", style.fade).putInt("blur", style.blur).putInt("opacity", style.opacity)
            .putFloat("zoom", style.zoom).putFloat("x", style.x).putFloat("y", style.y)
            .putFloat("aspect", style.aspect).commit())
        disabled = !style.enabled || id == null
        trim()
        version++
        dir.listFiles()?.filterNot { id != null && it.name.startsWith(id) }?.forEach { it.delete() }
    }

    // Copy while the picker grant is valid. Never persist the URI or the original metadata.
    fun decode(context: Context, uri: Uri): Bitmap {
        require(uri.scheme == "content")
        val file = File.createTempFile("wallpaper", ".tmp", context.cacheDir)
        try {
            requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                file.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        require(total <= 64L * 1024 * 1024)
                        output.write(buf, 0, n)
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= 28) {
                return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    val (w, h) = targetSize(info.size.width, info.size.height)
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
                    decoder.setTargetSize(w, h)
                }
            }
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, options)
            val (w, h) = targetSize(options.outWidth, options.outHeight)
            options.inJustDecodeBounds = false
            options.inSampleSize = 1
            while (options.outWidth / options.inSampleSize > w || options.outHeight / options.inSampleSize > h) {
                options.inSampleSize *= 2
            }
            val bitmap = requireNotNull(BitmapFactory.decodeFile(file.path, options))
            val orientation = runCatching {
                ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)
            }.getOrDefault(1)
            val matrix = Matrix()
            when (orientation) {
                2 -> matrix.setScale(-1f, 1f)
                3 -> matrix.setRotate(180f)
                4 -> matrix.setScale(1f, -1f)
                5 -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
                6 -> matrix.setRotate(90f)
                7 -> { matrix.setRotate(270f); matrix.postScale(-1f, 1f) }
                8 -> matrix.setRotate(270f)
                else -> return bitmap
            }
            return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        } finally {
            file.delete()
        }
    }

    fun targetSize(w: Int, h: Int): Pair<Int, Int> {
        require(w > 0 && h > 0 && w.toLong() * h <= 200_000_000L)
        val ratio = minOf(1.0, 4096.0 / max(w, h), sqrt(2_500_000.0 / (w.toDouble() * h)))
        return max(1, (w * ratio).toInt()) to max(1, (h * ratio).toInt())
    }

    // Two separable box filters with running sums. Work is bounded regardless of blur strength.
    fun soften(
        source: Bitmap,
        amount: Int,
        frost: FrostContrast? = null,
        tintSurfaceColor: Int = 0,
        tintFrostAlpha: Int = 0,
    ): Bitmap {
        if (amount == 0) return source
        val limit = if (frost == null) 900 else 240
        val factor = min(1f, limit.toFloat() / max(source.width, source.height))
        val w = max(1, (source.width * factor).roundToInt())
        val h = max(1, (source.height * factor).roundToInt())
        val small = Bitmap.createScaledBitmap(source, w, h, true)
        val pixels = IntArray(w * h)
        val tmp = IntArray(w * h)
        small.getPixels(pixels, 0, w, 0, 0, w, h)
        val radius = max(1, (amount * max(w, h) / 900f).roundToInt())
        val n = 2 * radius + 1
        fun pass(src: IntArray, dst: IntArray, width: Int, height: Int) {
            for (y in 0 until height) {
                val offset = y * width
                var a = 0
                var r = 0
                var g = 0
                var b = 0
                for (x in -radius until width + radius) {
                    val incoming = src[offset + x.coerceIn(0, width - 1)]
                    a += Color.alpha(incoming)
                    r += Color.red(incoming)
                    g += Color.green(incoming)
                    b += Color.blue(incoming)
                    if (x < radius) continue
                    dst[(x - radius) * height + y] = Color.argb(a / n, r / n, g / n, b / n)
                    val outgoing = src[offset + (x - radius * 2).coerceIn(0, width - 1)]
                    a -= Color.alpha(outgoing)
                    r -= Color.red(outgoing)
                    g -= Color.green(outgoing)
                    b -= Color.blue(outgoing)
                }
            }
        }
        repeat(2) {
            pass(pixels, tmp, w, h)
            pass(tmp, pixels, h, w)
        }
        if (frost != null) {
            for (i in pixels.indices) {
                val r = Color.red(pixels[i])
                val g = Color.green(pixels[i])
                val b = Color.blue(pixels[i])
                val shift = frost.offset((54 * r + 183 * g + 19 * b) shr 8)
                if (shift != 0) pixels[i] = Color.rgb(
                    (r + shift).coerceIn(0, 255), (g + shift).coerceIn(0, 255), (b + shift).coerceIn(0, 255)
                )
            }
        }
        if (tintFrostAlpha > 0) {
            bakeFrostTintPixels(pixels, tintFrostAlpha, tintSurfaceColor)
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888).apply { setHasAlpha(source.hasAlpha()) }
    }
}

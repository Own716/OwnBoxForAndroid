package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import kotlin.math.pow

class WallpaperStyleTest {
    @Test
    fun classicAndOutlineRemainDistinctWithWallpaper() {
        val color = 0xff546fa2.toInt()
        val classic = ProfileCardMark.resolve(selected = true, style = 0)
        val outline = ProfileCardMark.resolve(selected = true, style = 1)
        assertEquals(ProfileCardMark.SIDE_BAR, classic)
        assertEquals(null, classic.glassStroke(color))
        assertEquals(ProfileCardMark.OUTLINE, outline)
        assertEquals(color, outline.glassStroke(color))
    }

    @Test
    fun recycledUnselectedRowsHaveNeitherBarNorColoredOutline() {
        for (style in 0..1) {
            val mark = ProfileCardMark.resolve(selected = false, style = style)
            assertEquals(ProfileCardMark.NONE, mark)
            assertEquals(null, mark.glassStroke(0xff546fa2.toInt()))
        }
    }

    @Test
    fun localTintPreservesSafeTonesAndNeverReducesRequestedOpacity() {
        for (dark in listOf(false, true)) {
            val rgb = if (dark) 0x001E1E1E else 0x00FFFFFF
            val safe = if (dark) 0 else 0xFFFFFF
            val exposed = safe xor 0xFFFFFF
            var previous = 0
            for (opacity in 0..100) {
                val surface = WallpaperStyle(opacity = opacity).cardColor(rgb)
                val curve = FrostContrast(surface, dark)
                assertEquals(surface ushr 24, curve.tintAlpha(safe))
                val adjusted = curve.tintAlpha(exposed)
                assertTrue(adjusted >= previous && adjusted >= (surface ushr 24))
                if (opacity == 0) assertEquals(0, adjusted)
                if (opacity == 100) assertEquals(255, adjusted)
                previous = adjusted
                // Increasing the wallpaper brightness must not invert the gradient.
                // The 8-bit tint can introduce a one-step rounding difference.
                var last = -1
                val base = rgb and 255
                for (gray in 0..255) {
                    val tint = curve.tintAlpha(gray * 0x010101)
                    val seen = (gray * (255 - tint) + base * tint + 127) / 255
                    assertTrue(seen >= last - 1)
                    assertTrue(if (dark) seen <= maxOf(gray, base) else seen >= gray)
                    last = seen
                }
            }
            val curve = FrostContrast(WallpaperStyle().cardColor(rgb), dark)
            assertTrue(curve.tintAlpha(exposed) > curve.tintAlpha(safe))
        }
    }

    @Test
    fun clearGlassKeepsHighlightDetailAndSliderResponse() {
        for (dark in listOf(false, true)) {
            val rgb = if (dark) 0x001E1E1E else 0x00FFFFFF
            val exposure = if (dark) 0xEEEEEE else 0x111111
            fun alpha(percent: Int): Int {
                val tint = WallpaperStyle(opacity = percent).cardColor(rgb)
                return FrostContrast(tint, dark).tintAlpha(exposure)
            }
            assertTrue(alpha(5) < alpha(8))
            assertTrue(alpha(8) in 21..80)
            assertTrue(alpha(38) in 97..128)
            assertTrue(alpha(38) - alpha(8) >= 40)
            assertTrue(alpha(46) - alpha(38) >= 10)
            assertTrue(alpha(75) - alpha(46) >= 45)
        }
    }

    @Test
    fun plainTextKeepsOpaqueDistinctTonesOnBothReferenceSurfaces() {
        for (dark in listOf(false, true)) {
            val primary = WallpaperInk.primary(dark)
            val secondary = WallpaperInk.secondary(dark)
            assertEquals(255, primary ushr 24)
            assertEquals(255, secondary ushr 24)
            val surface = luminance(WallpaperInk.backdrop(dark)) + .05
            val title = luminance(primary) + .05
            val detail = luminance(secondary) + .05
            assertTrue(if (dark) title > detail && detail > surface else title < detail && detail < surface)
            assertTrue(maxOf(surface, detail) / minOf(surface, detail) >= 4.5)
        }
    }

    private fun luminance(color: Int): Double {
        fun channel(shift: Int): Double {
            val c = (color ushr shift and 255) / 255.0
            return if (c <= .04045) c / 12.92 else ((c + .055) / 1.055).pow(2.4)
        }
        return .2126 * channel(16) + .7152 * channel(8) + .0722 * channel(0)
    }

    @Test
    fun highOpacityKeepsBothTextLevelsReadableOverFlatColors() {
        // Include both ends, saturated colors, and the high-contrast sky/roof case.
        val channels = listOf(0, 32, 64, 96, 128, 160, 192, 224, 255)
        for (dark in listOf(false, true)) {
            val rgb = if (dark) 0x001E1E1E else 0x00FFFFFF
            for (opacity in listOf(74, 75, 85, 99)) {
                val style = WallpaperStyle(opacity = opacity, fade = 0, blur = 0)
                val surface = style.cardColor(rgb)
                val curve = FrostContrast(surface, dark)
                for (r in channels) for (g in channels) for (b in channels) {
                    val pixel = (r shl 16) or (g shl 8) or b
                    val baked = intArrayOf(pixel)
                    bakeFrostTintPixels(baked, style.frostAlpha(), surface, curve)
                    val alpha = baked[0] ushr 24
                    fun over(shift: Int): Int {
                        val src = baked[0] ushr shift and 255
                        val dst = pixel ushr shift and 255
                        return (src * alpha + dst * (255 - alpha) + 127) / 255
                    }
                    val result = (over(16) shl 16) or (over(8) shl 8) or over(0)
                    val background = luminance(result) + .05
                    for (ink in listOf(WallpaperInk.primary(dark), WallpaperInk.secondary(dark))) {
                        val foreground = luminance(ink) + .05
                        val ratio = maxOf(background, foreground) / minOf(background, foreground)
                        assertTrue("dark=$dark opacity=$opacity pixel=$pixel contrast=$ratio", ratio >= 4.5)
                    }
                }
            }
        }
    }

    @Test
    fun cardOpacityAndFrostAlphaCoverFullRange() {
        val zero = WallpaperStyle(opacity = 0)
        val zeroCard = zero.cardColor(0xFFFFFFFF.toInt())
        assertEquals(0, zeroCard ushr 24)
        assertEquals(0x00FFFFFF, zeroCard and 0x00FFFFFF)
        assertEquals(0, zero.frostAlpha())

        var previous = 0
        for (opacity in 1..99) {
            val alpha = WallpaperStyle(opacity = opacity).frostAlpha()
            assertTrue(alpha in 1..219 && alpha >= previous)
            previous = alpha
        }
        // At the normal presets we still see a substantial contribution from the sharp original.
        assertTrue(WallpaperStyle(opacity = 38).frostAlpha() in 75..126)
        assertTrue(WallpaperStyle(opacity = 46).frostAlpha() in 100..160)
        assertEquals(0, WallpaperStyle(opacity = 100).frostAlpha())
        assertEquals(0, WallpaperStyle(opacity = 46, fade = 100).frostAlpha())
        assertEquals(0, WallpaperStyle(opacity = -5).cardColor(0xFFFFFFFF.toInt()) ushr 24)
        assertEquals(255, WallpaperStyle(opacity = 120).cardColor(0xFFFFFFFF.toInt()) ushr 24)
    }

    @Test
    fun bakedFrostTintMatchesTwoPassCompositing() {
        fun pack(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b
        fun red(c: Int) = (c ushr 16) and 0xFF
        fun green(c: Int) = (c ushr 8) and 0xFF
        fun blue(c: Int) = c and 0xFF
        fun over(dst: Float, src: Float, srcA: Float) = src * srcA + dst * (1f - srcA)

        val bgPixels = intArrayOf(
            pack(255, 20, 40, 80),
            pack(255, 220, 180, 140),
            pack(255, 128, 128, 128),
        )
        val frostSamples = intArrayOf(
            pack(255, 45, 70, 110),
            pack(255, 200, 150, 90),
            pack(255, 10, 240, 130),
        )
        for (surfaceRgb in listOf(pack(0, 255, 255, 255), pack(0, 24, 26, 32))) {
            for (opacity in 1..99) {
                val style = WallpaperStyle(opacity = opacity)
                val frostA = style.frostAlpha()
                val surfA = (opacity * 255) / 100
                val surf = (surfA shl 24) or surfaceRgb
                val baked = frostSamples.copyOf()
                val contrast = FrostContrast(surf, red(surf) < 128)
                bakeFrostTintPixels(baked, frostA, surf, contrast)

                val a1 = frostA / 255f
                for (i in bgPixels.indices) {
                    val a2 = contrast.tintAlpha(frostSamples[i]) / 255f
                    val aOut = (baked[i] ushr 24) / 255f
                    val d = bgPixels[i]
                    val f = frostSamples[i]
                    val b = baked[i]
                    // Reference two-pass SRC_OVER: frost(a1) over d, then surf(a2) over result
                    val refR = over(over(red(d).toFloat(), red(f).toFloat(), a1), red(surf).toFloat(), a2)
                    val refG = over(over(green(d).toFloat(), green(f).toFloat(), a1), green(surf).toFloat(), a2)
                    val refB = over(over(blue(d).toFloat(), blue(f).toFloat(), a1), blue(surf).toFloat(), a2)
                    // Single-pass baked SRC_OVER
                    val gotR = over(red(d).toFloat(), red(b).toFloat(), aOut)
                    val gotG = over(green(d).toFloat(), green(b).toFloat(), aOut)
                    val gotB = over(blue(d).toFloat(), blue(b).toFloat(), aOut)
                    assertTrue("opacity=$opacity R diff: ref=$refR got=$gotR", kotlin.math.abs(refR - gotR) <= 2f)
                    assertTrue("opacity=$opacity G diff: ref=$refG got=$gotG", kotlin.math.abs(refG - gotG) <= 2f)
                    assertTrue("opacity=$opacity B diff: ref=$refB got=$gotB", kotlin.math.abs(refB - gotB) <= 2f)
                }
            }
        }
    }

    @Test
    fun fixedFrameCropsSquareWithoutStretchingAtEitherEdge() {
        val portrait = WallpaperStyle(aspect = 1080f / 2400)
        assertEquals(WallpaperSelection(660, 0, 1080, 2400), portrait.selection(2400, 2400))
        assertEquals(0, portrait.copy(x = 0f).selection(2400, 2400).left)
        assertEquals(1320, portrait.copy(x = 1f).selection(2400, 2400).left)
        assertEquals(WallpaperSelection(930, 600, 540, 1200),
            portrait.copy(zoom = 2f).selection(2400, 2400))
    }

    @Test
    fun fixedFrameKeepsThePinchAnchorAndClampsDragging() {
        val style = WallpaperStyle(aspect = .5f)
        val crop = style.crop(500, 1000, 2000, 1000)
        val enlarged = crop.zoomTo(style, 2f, 100f, 600f, 500, 1000)
        val region = enlarged.selection(2000, 1000)
        assertEquals(850, region.left + 50)
        assertEquals(600, region.top + 300)
        val bounds = enlarged.crop(500, 1000, 2000, 1000)
        val moved = bounds.move(enlarged, 1e6f, -1e6f)
        assertEquals(1f, moved.x, 0f)
        assertEquals(0f, moved.y, 0f)
        assertEquals(4f, crop.zoomTo(style, 10f, 0f, 0f, 500, 1000).zoom, 0f)
        assertEquals(1f, crop.zoomTo(style, .1f, 0f, 0f, 500, 1000).zoom, 0f)
    }

    @Test
    fun selectedPixelsAreWithinSourceAndMatchPreviewForAllOrientations() {
        for ((w, h) in listOf(1080 to 2400, 2400 to 1080, 1200 to 1200)) {
            for ((iw, ih) in listOf(3840 to 2160, 1080 to 2400, 3200 to 3200, 1 to 4096)) {
                for (zoom in listOf(1f, 1.6f, 4f)) {
                    val style = WallpaperStyle(aspect = w.toFloat() / h, zoom = zoom, x = .25f, y = .8f)
                    val region = style.selection(iw, ih)
                    val frame = style.crop(w, h, iw, ih)
                    assertTrue(region.width in 1..iw && region.height in 1..ih)
                    assertTrue(region.left in 0..iw - region.width && region.top in 0..ih - region.height)
                    assertEquals(frame.overflowX * style.x / frame.scale, region.left.toFloat(), 1f)
                    assertEquals(frame.overflowY * style.y / frame.scale, region.top.toFloat(), 1f)
                    assertEquals(w / frame.scale, region.width.toFloat(), 1f)
                    assertEquals(h / frame.scale, region.height.toFloat(), 1f)
                }
            }
        }
    }

    @Test
    fun squareCoversPortraitWithIdenticalScaleAndCenteredHorizontalCrop() {
        val style = WallpaperStyle()
        assertFalse(style.enabled)
        val result = style.crop(1080, 2400, 2400, 2400)
        assertEquals(1f, result.scale, .0001f)
        assertEquals(660f, result.overflowX * style.x, .01f)
        assertEquals(0f, result.overflowY, .01f)
    }

    @Test
    fun rotationAndZoomNeverLeaveExposedEdges() {
        for ((w, h) in listOf(1080 to 2400, 2400 to 1080, 450 to 450)) {
            for ((iw, ih) in listOf(1920 to 1080, 800 to 3200, 1 to 4096, 1080 to 2400)) {
                for (zoom in listOf(1f, 1.5f, 4f)) {
                    val c = WallpaperStyle(zoom = zoom).crop(w, h, iw, ih)
                    assertTrue(c.scale * iw >= w - .001f)
                    assertTrue(c.scale * ih >= h - .001f)
                    if (zoom == 1f) assertTrue(c.overflowX < .001f || c.overflowY < .001f)
                }
            }
        }
    }

    @Test
    fun decodeIsBoundedBeforeAllocatingPixels() {
        for ((iw, ih) in listOf(12000 to 9000, 6000 to 6000, 100 to 64000, 50 to 32)) {
            val (w, h) = HomeWallpaper.targetSize(iw, ih)
            assertTrue(w in 1..minOf(iw, 4096) && h in 1..minOf(ih, 4096))
            assertTrue(w * h <= 2_500_000)
        }
        assertThrows(IllegalArgumentException::class.java) { HomeWallpaper.targetSize(0, 5) }
        assertThrows(IllegalArgumentException::class.java) { HomeWallpaper.targetSize(60000, 60000) }
    }
}

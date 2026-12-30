package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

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
    fun frostedRowsKeepTonesOrderedAndPreserveTheMiddleAtDefaultOpacity() {
        for (dark in listOf(false, true)) {
            for (opacity in 0..100) {
                val curve = FrostContrast(opacity, dark)
                var last = -1
                for (input in 0..255) {
                    val output = input + curve.offset(input)
                    assertTrue(output in 0..255 && output >= last)
                    assertTrue(if (dark) output <= input else output >= input)
                    last = output
                }
                if (opacity == 100) assertEquals(0, curve.offset(if (dark) 255 else 0))
            }
            val normal = FrostContrast(WallpaperStyle().opacity, dark)
            assertEquals(0, normal.offset(128))
            assertTrue(if (dark) normal.offset(255) < 0 else normal.offset(0) > 0)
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
        for (opacity in 1..29) {
            val alpha = WallpaperStyle(opacity = opacity).frostAlpha()
            assertTrue(alpha in 1..219 && alpha >= previous)
            previous = alpha
        }
        for (opacity in 30..99) {
            assertEquals(220, WallpaperStyle(opacity = opacity).frostAlpha())
        }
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
                val combinedA = bakeFrostTintPixels(baked, frostA, surf)

                val a1 = frostA / 255f
                val a2 = surfA / 255f
                val aOut = combinedA / 255f
                for (i in bgPixels.indices) {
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
